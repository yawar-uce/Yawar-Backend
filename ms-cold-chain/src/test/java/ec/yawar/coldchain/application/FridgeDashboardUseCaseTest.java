package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.coldchain.application.FridgeDashboard.Freshness;
import ec.yawar.coldchain.application.FridgeDashboard.FridgePage;
import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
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
    private final FridgeDashboardUseCase useCase = new FridgeDashboardUseCase(port,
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

    /**
     * The count and the page of a list share one snapshot only if the transaction that the use case opens is REPEATABLE
     * READ: an inner REQUIRED transaction in the adapter joins it and cannot raise its isolation.
     */
    @Test
    void theListOpensItsOwnReadOnlyRepeatableReadTransaction() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        ProxyFactory factory = new ProxyFactory(useCase);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        when(port.list(any(), eq(0), eq(10), any())).thenReturn(new FridgePage(List.of(), 0, 10, 0));

        ((FridgeDashboardUseCase) factory.getProxy()).list(null, 0, 10);

        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(manager).getTransaction(definition.capture());
        assertThat(definition.getValue().getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThat(definition.getValue().isReadOnly()).isTrue();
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
}
