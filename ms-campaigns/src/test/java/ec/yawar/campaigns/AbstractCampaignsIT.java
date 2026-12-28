package ec.yawar.campaigns;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import ec.yawar.platform.envelope.EnvelopeCodec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real MongoDB 8.0 (a replica set of one node, as in every environment) and RabbitMQ 4.2, started once per JVM and
 * shared by every IT of ms-campaigns. The whole stack runs: security filter chain, controllers, use cases, MongoDB
 * adapters, outbox relay and consumers. Only the JWT decoder is replaced (tokens are built with {@code jwt()}, as in
 * the other services); the other services are played by the test.
 *
 * <p>Time is a test clock set to {@link #NOW} before every test and moved only by the test that needs it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Import(AbstractCampaignsIT.TestClockConfig.class)
public abstract class AbstractCampaignsIT {

    protected static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    protected static final JsonMapper JSON = JsonMapper.builder().build();
    protected static final Duration PATIENCE = Duration.ofSeconds(Long.getLong("it.patience", 60));

    /** The image of the local stack and of the chart. */
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0.40").withReplicaSet();

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    static {
        MONGO.start();
        RABBIT.start();
    }

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) {
        registry.add("spring.mongodb.uri", () -> MONGO.getConnectionString() + "/campaigns_db");
    }

    /** A clock the test moves explicitly; everything in the application reads this one. */
    public static final class TestClock extends Clock {
        private volatile Instant instant = NOW;

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired protected MockMvc mvc;
    @Autowired protected MongoTemplate mongo;
    @Autowired protected RabbitTemplate rabbit;
    @Autowired protected EnvelopeCodec codec;
    @Autowired TestClock clock;

    @BeforeEach
    void resetStateAndClock() {
        clock.set(NOW);
        for (String collection : mongo.getCollectionNames()) {
            mongo.getCollection(collection).deleteMany(new Document());   // the indexes stay
        }
    }

    protected void moveClockTo(Instant instant) {
        clock.set(instant);
    }

    /** The payloads of the messages of that type in the outbox, published or not, in the order they were written. */
    protected List<JsonNode> outbox(String eventType) {
        return outboxDocuments(eventType).stream()
                .map(document -> JSON.readTree(document.getString("payload"))).toList();
    }

    protected List<Document> outboxDocuments(String eventType) {
        return mongo.find(new Query(Criteria.where("eventType").is(eventType))
                .with(Sort.by("createdAt", "_id")), Document.class, "outbox");
    }

    protected long campaigns() {
        return mongo.getCollection("campaigns").countDocuments();
    }

    /** A token with that realm role. */
    protected static JwtRequestPostProcessor role(String role) {
        return roles(role);
    }

    /** A token of one person with all those realm roles. */
    protected static JwtRequestPostProcessor roles(String... roles) {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString())).authorities(
                Stream.of(roles).<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList());
    }
}
