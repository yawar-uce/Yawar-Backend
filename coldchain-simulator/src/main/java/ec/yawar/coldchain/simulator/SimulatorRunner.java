package ec.yawar.coldchain.simulator;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Publishes one reading of every fridge per tick, from a single thread, at the configured rate. A tick in which the
 * broker does not take a reading is counted and the run goes on (the client reconnects by itself): a sensor does not
 * stop because the network is down. Logs carry counts and fridge ids, never readings.
 */
public final class SimulatorRunner {

    private static final System.Logger LOG = System.getLogger(SimulatorRunner.class.getName());

    private final SimulatorConfig config;
    private final ReadingGenerator generator;
    private final ReadingSink sink;
    private final AtomicLong tick = new AtomicLong();
    private final AtomicLong published = new AtomicLong();
    private final AtomicLong silent = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private ScheduledExecutorService scheduler;

    public SimulatorRunner(SimulatorConfig config, ReadingGenerator generator, ReadingSink sink) {
        this.config = config;
        this.generator = generator;
        this.sink = sink;
    }

    /** One tick: every fridge gets its reading for this moment, or nothing while it is silent. */
    void tickOnce() {
        long n = tick.getAndIncrement();
        for (int i = 0; i < config.fridgeIds().size(); i++) {
            Optional<String> payload = generator.payload(i, n);
            if (payload.isEmpty()) {
                silent.incrementAndGet();
                continue;
            }
            try {
                sink.publish(config.fridgeIds().get(i), payload.get());
                published.incrementAndGet();
            } catch (Exception e) {
                if (failed.getAndIncrement() % 100 == 0) {
                    LOG.log(System.Logger.Level.WARNING, "a reading of fridge {0} was not published ({1} so far): {2}",
                            config.fridgeIds().get(i), failed.get(), e.getClass().getSimpleName());
                }
            }
        }
    }

    /** Starts the periodic publishing; {@link #stop()} ends it. */
    public synchronized void start() {
        if (scheduler != null) {
            throw new IllegalStateException("already running");
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "coldchain-simulator");
            thread.setDaemon(false);
            return thread;
        });
        Duration period = config.period();
        scheduler.scheduleAtFixedRate(this::tickOnce, 0, period.toNanos(), TimeUnit.NANOSECONDS);
        LOG.log(System.Logger.Level.INFO, "simulating {0} fridge(s), scenario {1}, {2} reading(s) per second each",
                config.fridgeIds().size(), config.scenario(), config.readingsPerSecond());
    }

    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdown();
            try {
                scheduler.awaitTermination(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            scheduler = null;
        }
        LOG.log(System.Logger.Level.INFO, "stopped: {0} published, {1} silent, {2} failed", published.get(),
                silent.get(), failed.get());
    }

    public long published() {
        return published.get();
    }

    public long silent() {
        return silent.get();
    }

    public long failed() {
        return failed.get();
    }
}
