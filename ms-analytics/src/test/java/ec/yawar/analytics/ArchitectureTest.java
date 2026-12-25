package ec.yawar.analytics;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Hexagonal rules of YAW-DOC-07 §7.4, checked on every build. A rule about a layer that has no class yet passes
 * ({@code allowEmptyShould}); it starts to bite with the first class of that layer.
 */
@AnalyzeClasses(packages = "ec.yawar.analytics", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkCode = noClasses().that().resideInAPackage("..analytics.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "java.net.http..",
                    "ec.yawar.platform..")
            .as("the domain is plain Java: no Spring, ClickHouse or platform imports")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule domainDoesNotSeeOuterLayers = noClasses().that().resideInAPackage("..analytics.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..analytics.application..",
                    "..analytics.infrastructure..", "..analytics.interfaces..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule applicationDoesNotSeeAdapters = noClasses()
            .that().resideInAPackage("..analytics.application..")
            .should().dependOnClassesThat().resideInAnyPackage("..analytics.infrastructure..",
                    "..analytics.interfaces..", "org.springframework.amqp..")
            .as("the use cases read events and the database through ports: no broker and no adapter")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule restAdapterDoesNotSeeOtherAdapters = noClasses()
            .that().resideInAPackage("..analytics.interfaces..")
            .should().dependOnClassesThat().resideInAPackage("..analytics.infrastructure..")
            .as("controllers talk to use cases, never to persistence or messaging adapters")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule theBrokerStaysInTheMessagingAdapter = noClasses()
            .that().resideInAPackage("..analytics..")
            .and().resideOutsideOfPackage("..analytics.infrastructure.messaging..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.amqp..")
            .as("RabbitMQ is behind the port EventSource: changing the source of the events touches one package")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule noRelationalDatabase = noClasses().that().resideInAPackage("..analytics..")
            .should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "jakarta.persistence..",
                    "org.springframework.jdbc..")
            .as("the database of ms-analytics is ClickHouse over HTTP: no JDBC and no JPA");

    @ArchTest
    static final ArchRule httpOnlyToClickHouse = noClasses().that().resideInAPackage("..analytics..")
            .and().resideOutsideOfPackage("..analytics.infrastructure.clickhouse..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web.client..",
                    "org.springframework.web.reactive.function.client..", "java.net.http..", "feign..")
            .as("no REST between services (C-02): the only HTTP client is the one of ClickHouse, in its adapter");
}
