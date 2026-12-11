package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.coldchain.application.FridgeDashboard.Freshness;
import ec.yawar.coldchain.application.FridgeDashboard.FridgePage;
import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
import ec.yawar.coldchain.application.FridgeErrors.InvalidExcursionsQueryException;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.ExcursionStatus;
import ec.yawar.coldchain.domain.Fridge;
import ec.yawar.coldchain.domain.FridgeStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;

class FridgeDashboardUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
    private final FridgeDashboard port = mock(FridgeDashboard.class);
    private final FridgeRepository fridges = mock(FridgeRepository.class);
    private final FridgeDashboardUseCase useCase = new FridgeDashboardUseCase(port, fridges,
            new DashboardSettings(Duration.ofSeconds(60)), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void theListAsksForOnePageNoBiggerThanTheLimitAtTheCurrentInstant() {
        when(port.list(any(), eq(2), eq(FridgeDashboardUseCase.MAX_PAGE_SIZE), any()))
                .thenReturn(new FridgePage(List.of(), 2, 50, 0));

        useCase.list(FridgeStatus.EXCURSION, 2, 500);

        ArgumentCaptor<Freshness> freshness = ArgumentCaptor.forClass(Freshness.class);
        verify(port).list(eq(FridgeStatus.EXCURSION), eq(2), eq(50), freshness.capture());
        assertThat(freshness.getValue().now()).isEqualTo(NOW);
        assertThat(freshness.getValue().staleBefore()).isEqualTo(NOW.minusSeconds(60));
    }

    /** The use case behind a transaction proxy, as Spring builds it, on a manager that records the definitions. */
    private FridgeDashboardUseCase inTransaction(PlatformTransactionManager manager) {
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        ProxyFactory factory = new ProxyFactory(useCase);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (FridgeDashboardUseCase) factory.getProxy();
    }

    private static TransactionDefinition openedBy(PlatformTransactionManager manager) {
        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(manager).getTransaction(definition.capture());
        return definition.getValue();
    }

    /**
     * The count and the page of a list share one snapshot only if the transaction that the use case opens is REPEATABLE
     * READ: an inner REQUIRED transaction in the adapter joins it and cannot raise its isolation.
     */
    @Test
    void theListOpensItsOwnReadOnlyRepeatableReadTransaction() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(port.list(any(), eq(0), eq(10), any())).thenReturn(new FridgePage(List.of(), 0, 10, 0));

        inTransaction(manager).list(null, 0, 10);

        assertThat(openedBy(manager).getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThat(openedBy(manager).isReadOnly()).isTrue();
    }

    @Test
    void theExcursionHistoryOpensItsOwnReadOnlyRepeatableReadTransaction() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        UUID id = UUID.randomUUID();
        when(fridges.find(id)).thenReturn(Optional.of(Fridge.register("F", UUID.randomUUID(), Component.PLASMA, null, null)));

        inTransaction(manager).excursions(id, null, null, null, 0, 10);

        assertThat(openedBy(manager).getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThat(openedBy(manager).isReadOnly()).isTrue();
    }

    @Test
    void aFridgeThatDoesNotExistIsNotFound() {
        UUID id = UUID.randomUUID();
        when(port.find(eq(id), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.detail(id)).isInstanceOf(FridgeNotFoundException.class);
    }

    @Test
    void theStalenessLimitIsBounded() {
        assertThat(new DashboardSettings(Duration.ofSeconds(10)).staleAfter()).isEqualTo(Duration.ofSeconds(10));
        assertThat(new DashboardSettings(Duration.ofDays(1)).staleAfter()).isEqualTo(Duration.ofDays(1));
        assertThatThrownBy(() -> new DashboardSettings(Duration.ofSeconds(9))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DashboardSettings(Duration.ofDays(1).plusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DashboardSettings(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHistoryPeriodDefaultsToTheLastThirtyDaysAndIsBounded() {
        assertThat(useCase.period(null, null)).isEqualTo(new FridgeDashboardUseCase.Period(NOW.minus(Duration.ofDays(30)), NOW));
        assertThat(useCase.period(null, NOW.minusSeconds(100)).from()).isEqualTo(NOW.minusSeconds(100).minus(Duration.ofDays(30)));
        assertThat(useCase.period(NOW.minus(Duration.ofDays(366)), null).to()).isEqualTo(NOW);

        assertThatThrownBy(() -> useCase.period(NOW.minus(Duration.ofDays(366)).minusSeconds(1), null))
                .isInstanceOfSatisfying(InvalidExcursionsQueryException.class, e -> assertThat(e.field()).isEqualTo("to"));
        assertThatThrownBy(() -> useCase.period(NOW, NOW)).isInstanceOfSatisfying(InvalidExcursionsQueryException.class,
                e -> assertThat(e.field()).isEqualTo("from"));
        assertThatThrownBy(() -> useCase.period(Instant.parse("1999-12-31T23:59:59Z"), NOW))
                .isInstanceOf(InvalidExcursionsQueryException.class);
        assertThatThrownBy(() -> useCase.period(NOW, Instant.parse("2100-01-02T00:00:00Z")))
                .isInstanceOf(InvalidExcursionsQueryException.class);
    }

    @Test
    void theHistoryOfAnUnknownFridgeIsNotFoundAndNothingIsQueried() {
        UUID id = UUID.randomUUID();
        when(fridges.find(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.excursions(id, null, null, null, 0, 20)).isInstanceOf(FridgeNotFoundException.class);
        verify(port, never()).excursions(any(), any(), any(), any(), anyInt(), anyInt(), any());
    }

    @Test
    void theHistoryAsksForOnePageNoBiggerThanTheLimit() {
        UUID id = UUID.randomUUID();
        when(fridges.find(id)).thenReturn(Optional.of(Fridge.register("F", UUID.randomUUID(), Component.PLASMA, null, null)));
        when(port.excursions(any(), any(), any(), any(), anyInt(), anyInt(), any()))
                .thenReturn(new FridgeDashboard.ExcursionPage(List.of(), 1, 50, 0));

        useCase.excursions(id, ExcursionStatus.CLOSED, NOW.minusSeconds(3600), NOW, 1, 999);

        verify(port).excursions(id, ExcursionStatus.CLOSED, NOW.minusSeconds(3600), NOW, 1, 50, NOW);
    }
}
