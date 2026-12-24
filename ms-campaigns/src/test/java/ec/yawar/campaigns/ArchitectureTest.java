package ec.yawar.campaigns;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Hexagonal rules of YAW-DOC-07 §7.4, checked on every build. A rule about a layer that has no class yet passes
 * ({@code allowEmptyShould}); it starts to bite with the first class of that layer.
 */
@AnalyzeClasses(packages = "ec.yawar.campaigns", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkCode = noClasses().that().resideInAPackage("..campaigns.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "com.mongodb..", "org.bson..",
                    "ec.yawar.platform..")
            .as("the domain is plain Java: no Spring, MongoDB or platform imports")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule domainDoesNotSeeOuterLayers = noClasses().that().resideInAPackage("..campaigns.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..campaigns.application..",
                    "..campaigns.infrastructure..", "..campaigns.interfaces..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule applicationDoesNotSeeAdapters = noClasses()
            .that().resideInAPackage("..campaigns.application..")
            .should().dependOnClassesThat().resideInAnyPackage("..campaigns.infrastructure..",
                    "..campaigns.interfaces..", "com.mongodb..", "org.bson..", "org.springframework.data.mongodb..",
                    "org.springframework.amqp..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule restAdapterDoesNotSeeOtherAdapters = noClasses()
            .that().resideInAPackage("..campaigns.interfaces..")
            .should().dependOnClassesThat().resideInAPackage("..campaigns.infrastructure..")
            .as("controllers talk to use cases, never to persistence or messaging adapters")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule mongoStaysInThePersistenceAdapter = noClasses()
            .that().resideInAPackage("..campaigns..")
            .and().resideOutsideOfPackage("..campaigns.infrastructure.persistence..")
            .should().dependOnClassesThat().resideInAnyPackage("com.mongodb..", "org.bson..",
                    "org.springframework.data.mongodb..")
            .as("only the persistence adapter touches MongoDB");

    @ArchTest
    static final ArchRule noRelationalDatabase = noClasses().that().resideInAPackage("..campaigns..")
            .should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "jakarta.persistence..",
                    "org.springframework.jdbc..")
            .as("the database of ms-campaigns is MongoDB: no JDBC and no JPA");

    @ArchTest
    static final ArchRule noHttpClientsToOtherServices = noClasses().that().resideInAPackage("..campaigns..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web.client..",
                    "org.springframework.web.reactive.function.client..", "java.net.http..", "feign..")
            .as("no REST between services (C-02): integrate through RabbitMQ");
}
