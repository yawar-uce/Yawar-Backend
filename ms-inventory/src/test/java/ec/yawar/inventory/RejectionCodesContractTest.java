package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReservationNotFoundException;
import ec.yawar.inventory.application.ReservationService.SagaCommand;
import ec.yawar.inventory.application.port.out.InventoryEvents.CommandRejection;
import ec.yawar.inventory.domain.InvalidUnitTransitionException;
import ec.yawar.inventory.domain.Reservation.InvalidReservationStateException;
import ec.yawar.inventory.domain.UnitRuleException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The rejection codes of the dispatch saga are a contract with ms-distribution: {@code docs/asyncapi/ms-inventory.yaml}
 * (member {@code x-rejections} of the payload {@code CommandRejected}) and the table "Rejection codes" of the README
 * must list exactly the codes this service publishes, the commands each one answers, its cause and the compensation
 * expected from the saga. {@code CommandRejectionMatrixIT} proves the same cells against the running service.
 */
class RejectionCodesContractTest {

    private static final Path ASYNCAPI = Path.of("..", "docs", "asyncapi", "ms-inventory.yaml");
    private static final Path README = Path.of("README.md");
    private static final String RESERVE = SagaCommand.Type.RESERVE.routingKey();
    private static final String RELEASE = SagaCommand.Type.RELEASE.routingKey();
    private static final String DISPATCH = SagaCommand.Type.DISPATCH.routingKey();
    private static final String DELIVER = SagaCommand.Type.DELIVER.routingKey();

    /** What the code publishes: a code, its reason and the commands that can be answered with it. */
    private record Rejection(String code, CommandRejection reason, List<String> commands) {
    }

    private static final List<Rejection> PUBLISHED = List.of(
            new Rejection(ReservationService.RELEASED_BEFORE_RESERVED_CODE, CommandRejection.RELEASED_BEFORE_RESERVED,
                    List.of(RESERVE)),
            new Rejection(UnitRuleException.Rule.UNIT_EXPIRED.code(), CommandRejection.UNIT_NOT_ELIGIBLE,
                    List.of(RESERVE, DISPATCH)),
            new Rejection(InvalidUnitTransitionException.ERROR_CODE, CommandRejection.UNIT_NOT_ELIGIBLE,
                    List.of(RESERVE, RELEASE, DISPATCH, DELIVER)),
            new Rejection(ReservationNotFoundException.ERROR_CODE, CommandRejection.RESERVATION_NOT_FOUND,
                    List.of(DISPATCH, DELIVER)),
            new Rejection(InvalidReservationStateException.ERROR_CODE, CommandRejection.INVALID_RESERVATION_STATE,
                    List.of(RELEASE, DISPATCH, DELIVER)));

    private static JsonNode payload;
    private static List<String> readmeRows;

    @BeforeAll
    static void readTheContracts() throws Exception {
        ObjectMapper yaml = YAMLMapper.builder().build();
        payload = yaml.readTree(Files.readString(ASYNCAPI)).path("components").path("schemas").path("CommandRejected");
        String readme = Files.readString(README);
        int start = readme.indexOf("### Rejection codes");
        assertThat(start).as("README has the section \"### Rejection codes\"").isNotNegative();
        int end = readme.indexOf("\n#", start + 1);
        readmeRows = readme.substring(start, end < 0 ? readme.length() : end).lines()
                .filter(line -> line.startsWith("| `")).toList();
    }

    private static Set<String> cells(List<Rejection> rejections) {
        Set<String> cells = new TreeSet<>();
        for (Rejection rejection : rejections) {
            for (String command : rejection.commands()) {
                cells.add(command + " -> " + rejection.reason() + " / " + rejection.code());
            }
        }
        return cells;
    }

    private static Set<String> texts(JsonNode array) {
        Set<String> texts = new TreeSet<>();
        for (JsonNode element : array) {
            texts.add(element.asString());
        }
        return texts;
    }

    @Test
    void theAsyncApiListsEveryCommandAndReasonOfTheCode() {
        assertThat(texts(payload.path("properties").path("commandType").path("enum"))).containsExactlyInAnyOrder(
                Arrays.stream(SagaCommand.Type.values()).map(SagaCommand.Type::routingKey).toArray(String[]::new));
        assertThat(texts(payload.path("properties").path("reason").path("enum"))).containsExactlyInAnyOrder(
                Arrays.stream(CommandRejection.values()).map(Enum::name).toArray(String[]::new));
        assertThat(texts(payload.path("properties").path("code").path("examples"))).containsExactlyInAnyOrder(
                PUBLISHED.stream().map(Rejection::code).toArray(String[]::new));
    }

    @Test
    void theAsyncApiTableOfRejectionsIsExactlyWhatTheServicePublishes() {
        Set<String> documented = new TreeSet<>();
        for (JsonNode row : payload.path("x-rejections")) {
            for (JsonNode command : row.path("commands")) {
                documented.add(command.asString() + " -> " + row.path("reason").asString() + " / "
                        + row.path("code").asString());
            }
            assertThat(row.path("cause").asString("")).as("cause of %s", row.path("code")).isNotBlank();
            assertThat(row.path("compensation").asString("")).as("compensation of %s", row.path("code"))
                    .isNotBlank();
        }
        assertThat(documented).isEqualTo(cells(PUBLISHED));
    }

    @Test
    void theReadmeHasOneRowPerCodeWithItsReasonItsCommandsAndTheCompensation() {
        assertThat(readmeRows).as("one row per code").hasSize(PUBLISHED.size());
        for (Rejection rejection : PUBLISHED) {
            List<String> rows = readmeRows.stream().filter(r -> r.startsWith("| `" + rejection.code() + "` |"))
                    .toList();
            assertThat(rows).as("row of %s", rejection.code()).hasSize(1);
            String[] columns = rows.getFirst().split("\\|");
            // | code | reason | commands | cause | compensation |
            assertThat(columns).as("columns of %s", rejection.code()).hasSize(6);
            assertThat(columns[2]).contains("`" + rejection.reason() + "`");
            for (SagaCommand.Type type : SagaCommand.Type.values()) {
                assertThat(columns[3].contains("`" + type.routingKey() + "`"))
                        .as("%s names %s", rejection.code(), type.routingKey())
                        .isEqualTo(rejection.commands().contains(type.routingKey()));
            }
            assertThat(columns[4]).as("cause of %s", rejection.code()).isNotBlank();
            assertThat(columns[5]).as("compensation of %s", rejection.code()).isNotBlank();
        }
    }
}
