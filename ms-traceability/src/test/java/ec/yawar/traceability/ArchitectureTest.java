package ec.yawar.traceability;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Hexagonal rules of YAW-DOC-07 §7.4, checked on every build. The scaffold has no domain nor use cases yet. */
@AnalyzeClasses(packages = "ec.yawar.traceability", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkCode = noClasses().that().resideInAPackage("..traceability.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.persistence..",
                    "org.hibernate..", "ec.yawar.platform..")
            .as("the domain is plain Java: no Spring, JPA or platform imports").allowEmptyShould(true);

    @ArchTest
    static final ArchRule domainDoesNotSeeOuterLayers = noClasses().that().resideInAPackage("..traceability.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..traceability.application..",
                    "..traceability.infrastructure..", "..traceability.interfaces..").allowEmptyShould(true);

    @ArchTest
    static final ArchRule applicationDoesNotSeeAdapters = noClasses()
            .that().resideInAPackage("..traceability.application..")
            .should().dependOnClassesThat().resideInAnyPackage("..traceability.infrastructure..",
                    "..traceability.interfaces..", "jakarta.persistence..", "org.hibernate..",
                    "org.springframework.amqp..", "org.springframework.jdbc..").allowEmptyShould(true);

    @ArchTest
    static final ArchRule restAdapterDoesNotSeeOtherAdapters = noClasses()
            .that().resideInAPackage("..traceability.interfaces..")
            .should().dependOnClassesThat().resideInAPackage("..traceability.infrastructure..")
            .as("controllers talk to use cases, never to persistence or messaging adapters");

    @ArchTest
    static final ArchRule nothingIsPublished = noClasses().that().resideInAPackage("..traceability..")
            .should().dependOnClassesThat().resideInAPackage("ec.yawar.platform.outbox..")
            .as("ms-traceability only listens: it never writes to the outbox");

    @ArchTest
    static final ArchRule noHttpClientsToOtherServices = noClasses().that().resideInAPackage("..traceability..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web.client..",
                    "org.springframework.web.reactive.function.client..", "java.net.http..", "feign..")
            .as("no REST between services (C-02): integrate through RabbitMQ");
}
