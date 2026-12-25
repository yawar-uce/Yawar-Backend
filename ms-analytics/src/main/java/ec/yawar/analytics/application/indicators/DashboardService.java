package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** The indicators of a period. */
@Service
public class DashboardService {

    private final IndicatorsReader reader;
    private final Clock clock;
    private final ShortMemory<Question, Dashboard> memory;

    /** What makes two requests the same question: the answer of one serves the other. */
    private record Question(Dataset dataset, Period period, UUID pointId) {
    }

    public DashboardService(IndicatorsReader reader, Clock clock, IndicatorsSettings settings) {
        this.reader = reader;
        this.clock = clock;
        this.memory = new ShortMemory<>(settings::cacheTtl, System::nanoTime);
    }

    /**
     * Without dates, the last 30 days up to today. With a point, the stock, the donations, the expiry and the stock
     * alerts are those of that point; the demand, the excursions and the campaigns are always those of the network.
     * The same question asked again within the configured time gets the same answer without reading again.
     *
     * @throws ec.yawar.analytics.domain.indicators.InvalidPeriodException the dates do not make a period
     * @throws AnalyticsUnavailableException                               the history cannot be read now
     */
    public Dashboard dashboard(Dataset dataset, LocalDate from, LocalDate to, UUID pointId) {
        Period period = Period.of(from, to, Period.today(clock));
        return memory.get(new Question(dataset, period, pointId), () -> read(dataset, period, pointId));
    }

    private Dashboard read(Dataset dataset, Period period, UUID pointId) {
        Instant now = clock.instant();
        DataSpan span = reader.span(dataset);
        return new Dashboard(dataset, period, span.updatedAt(), span.dataSince(), pointId,
                reader.stock(dataset, pointId, now),
                reader.donations(dataset, period, pointId),
                reader.expiry(dataset, period, pointId),
                reader.demand(dataset, period),
                reader.alerts(dataset, period, pointId),
                reader.campaigns(dataset, period));
    }
}
