package ec.yawar.coldchain.simulator;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Entry point: {@code java -jar coldchain-simulator.jar}, configured by environment variables only. */
public final class SimulatorMain {

    private static final System.Logger LOG = System.getLogger(SimulatorMain.class.getName());

    private SimulatorMain() {
    }

    public static void main(String[] args) throws Exception {
        SimulatorConfig config;
        try {
            config = SimulatorConfig.fromEnvironment(System.getenv());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "not started: {0}", e.getMessage());
            System.exit(2);
            return;
        }
        LOG.log(System.Logger.Level.INFO, "fridge ids: {0}", config.fridgeIds());
        try (ReadingSink sink = new PahoReadingSink(config)) {
            SimulatorRunner runner = new SimulatorRunner(config, new ReadingGenerator(config, Instant.now()), sink);
            CountDownLatch done = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                runner.stop();
                done.countDown();
            }));
            runner.start();
            if (config.runFor().isZero()) {
                done.await();
            } else {
                done.await(config.runFor().toMillis(), TimeUnit.MILLISECONDS);
                runner.stop();
            }
        }
    }
}
