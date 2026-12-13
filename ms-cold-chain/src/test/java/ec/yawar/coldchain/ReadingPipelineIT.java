package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/** Load and ordering of the pipeline: several fridges publishing several readings per second. */
class ReadingPipelineIT extends AbstractPipelineIT {

    @Test
    void aBurstOfTwentyFridgesAtFiveReadingsPerSecondIsStoredExactlyOnce() throws Exception {
        int fridges = 20;
        int perSecond = 5;
        int seconds = 10;
        int perFridge = perSecond * seconds;
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < fridges; i++) {
            ids.add(UUID.randomUUID());
        }
        Instant base = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.MILLIS);
        AtomicInteger published = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        ScheduledExecutorService sensors = Executors.newScheduledThreadPool(8);
        CountDownLatch done = new CountDownLatch(fridges);
        long started = System.nanoTime();
        for (UUID fridge : ids) {
            AtomicInteger tick = new AtomicInteger();
            sensors.scheduleAtFixedRate(() -> {
                int n = tick.getAndIncrement();
                if (n >= perFridge) {
                    return;
                }
                try {
                    String payload = payload(base.plusMillis(n * 200L), 3.0 + (n % 10) / 10.0);
                    publish(fridge, payload);
                    published.incrementAndGet();
                    if (n % 10 == 0) {
                        publish(fridge, payload);     // a QoS 1 duplicate of one in ten
                        published.incrementAndGet();
                    }
                } catch (Exception e) {
                    failures.incrementAndGet();
                }
                if (n == perFridge - 1) {
                    done.countDown();
                }
            }, 0, 1000 / perSecond, TimeUnit.MILLISECONDS);
        }
        assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
        sensors.shutdown();
        assertThat(sensors.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        long publishedNanos = System.nanoTime() - started;

        Awaitility.await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            for (UUID fridge : ids) {
                assertThat(readings(fridge)).isEqualTo(perFridge);
            }
        });
        double storedSeconds = (System.nanoTime() - started) / 1e9;

        assertThat(failures.get()).isZero();
        for (UUID fridge : ids) {
            assertThat(jdbc.sql("SELECT count(DISTINCT ts) FROM reading WHERE sensor_id = ?").param(fridge)
                    .query(Long.class).single()).isEqualTo(perFridge);
        }
        System.out.printf("BURST_RATE fridges=%d offered=%d msgs (%d unique) in %.1f s = %.0f msg/s; all stored %.1f s "
                + "after the start (%.0f unique readings/s)%n", fridges, published.get(), fridges * perFridge,
                publishedNanos / 1e9, published.get() / (publishedNanos / 1e9), storedSeconds,
                fridges * perFridge / storedSeconds);
    }

    @Test
    void theMaximumRateOfOneIngestorIsMeasuredWithAnUnpacedBurst() throws Exception {
        int fridges = 20;
        int perFridge = 100;
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < fridges; i++) {
            ids.add(UUID.randomUUID());
        }
        Instant base = Instant.now().minusSeconds(900).truncatedTo(ChronoUnit.MILLIS);
        long started = System.nanoTime();
        for (int n = 0; n < perFridge; n++) {
            for (UUID fridge : ids) {
                publish(fridge, payload(base.plusSeconds(n), 4.0));
            }
        }
        Awaitility.await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            for (UUID fridge : ids) {
                assertThat(readings(fridge)).isEqualTo(perFridge);
            }
        });
        double seconds = (System.nanoTime() - started) / 1e9;
        System.out.printf("MAX_RATE %d readings from %d fridges stored in %.1f s = %.0f readings/s%n",
                fridges * perFridge, fridges, seconds, fridges * perFridge / seconds);
    }

    @Test
    void aBacklogHeldByTheBrokerIsDrainedWhenTheIngestorComesBack() throws Exception {
        int backlog = 400;
        UUID fridge = UUID.randomUUID();
        Instant base = Instant.now().minusSeconds(1200).truncatedTo(ChronoUnit.MILLIS);

        mqttAdapter.stop();
        try {
            for (int n = 0; n < backlog; n++) {
                publish(fridge, payload(base.plusSeconds(n), 4.0));
            }
        } finally {
            mqttAdapter.start();
        }

        long started = System.nanoTime();
        awaitReadings(fridge, backlog);
        System.out.printf("BACKLOG_DRAIN %d readings kept by the broker stored %.1f s after the ingestor returned%n",
                backlog, (System.nanoTime() - started) / 1e9);
        assertThat(timesOf(fridge)).hasSize(backlog).doesNotHaveDuplicates();
    }

    @Test
    void theReadingsOfAFridgeShareOnePartitionAndKeepTheirOrderInKafka() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant base = Instant.now().minusSeconds(300).truncatedTo(ChronoUnit.MILLIS);
        for (int n = 0; n < 30; n++) {
            publish(fridge, payload(base.plusSeconds(n), 4.0));
        }
        awaitReadings(fridge, 30);

        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "it-order-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<String, byte[]>> mine = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(props)) {
            List<TopicPartition> partitions = consumer.partitionsFor("coldchain.readings").stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> {
                consumer.poll(Duration.ofMillis(200)).forEach(r -> {
                    if (fridge.toString().equals(r.key())) {
                        mine.add(r);
                    }
                });
                return mine.size() >= 30;
            });
        }

        Set<Integer> partitionsUsed = new HashSet<>();
        mine.forEach(r -> partitionsUsed.add(r.partition()));
        assertThat(partitionsUsed).hasSize(1);
        List<Long> offsets = mine.stream().map(ConsumerRecord::offset).toList();
        assertThat(offsets).isSorted();
        List<String> times = mine.stream().map(r -> new String(r.value())).toList();
        for (int n = 0; n < 30; n++) {
            assertThat(times.get(n)).contains(base.plusSeconds(n).toString());
        }
    }
}
