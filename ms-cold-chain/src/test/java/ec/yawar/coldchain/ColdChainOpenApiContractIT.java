package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;

/**
 * V-02: the OpenAPI document served by the running service is the committed {@code docs/openapi/ms-cold-chain.yaml}.
 * After an intentional API change regenerate it with {@code make contract S=ms-cold-chain CONTRACT_UPDATE=true} (or
 * {@code -Dcontract.update=true}) and commit the diff.
 */
class ColdChainOpenApiContractIT extends AbstractPipelineIT {

    @Autowired MockMvc mvc;

    @Test
    void contract_openapi_matchesCommittedSpec() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertThat(response.getStatus()).as("GET /v3/api-docs").isEqualTo(200);
        JsonNode actual = ContractFiles.YAML.readTree(response.getContentAsString());

        if (Boolean.getBoolean("contract.update")) {
            assertThat(System.getenv("CI")).as("-Dcontract.update=true must never run in CI").isNull();
            ContractFiles.write(ContractFiles.OPENAPI, actual);
            return;
        }
        Path generated = Path.of("target", "openapi-actual.yaml");
        ContractFiles.write(generated, actual);
        assertThat(Files.exists(ContractFiles.OPENAPI))
                .as("docs/openapi/ms-cold-chain.yaml is missing: run with -Dcontract.update=true").isTrue();
        // JsonNode equality ignores key order; arrays keep theirs.
        assertThat(actual)
                .as("The served OpenAPI differs from docs/openapi/ms-cold-chain.yaml. The served spec was written "
                        + "to ms-cold-chain/target/openapi-actual.yaml. If the change is intended run: "
                        + "make contract S=ms-cold-chain CONTRACT_UPDATE=true  (or mvn verify -Dcontract.update=true) "
                        + "and commit docs/openapi/ms-cold-chain.yaml.")
                .isEqualTo(ContractFiles.read(ContractFiles.OPENAPI));
    }
}
