package ec.yawar.inventory;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Hexagonal rules of YAW-DOC-07 §7.4, checked on every build. */
@AnalyzeClasses(packages = "ec.yawar.inventory", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkCode = noClasses().that().resideInAPackage("..inventory.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.persistence..",
                    "org.hibernate..", "ec.yawar.platform..")
            .as("the domain is plain Java: no Spring, JPA or platform imports");

    @ArchTest
    static final ArchRule domainDoesNotSeeOuterLayers = noClasses().that().resideInAPackage("..inventory.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..inventory.application..",
                    "..inventory.infrastructure..", "..inventory.interfaces..");

    @ArchTest
    static final ArchRule applicationDoesNotSeeAdapters = noClasses()
            .that().resideInAPackage("..inventory.application..")
            .should().dependOnClassesThat().resideInAnyPackage("..inventory.infrastructure..",
                    "..inventory.interfaces..", "jakarta.persistence..", "org.hibernate..",
                    "org.springframework.amqp..", "org.springframework.jdbc..");

    @ArchTest
    static final ArchRule restAdapterDoesNotSeeOtherAdapters = noClasses()
            .that().resideInAPackage("..inventory.interfaces..")
            .should().dependOnClassesThat().resideInAPackage("..inventory.infrastructure..")
            .as("controllers talk to use cases, never to persistence or messaging adapters");

    @ArchTest
    static final ArchRule jpaStaysInThePersistenceAdapter = noClasses()
            .that().resideOutsideOfPackage("..inventory.infrastructure.persistence..")
            .should().dependOnClassesThat().resideInAnyPackage("jakarta.persistence..", "org.hibernate..");

    @ArchTest
    static final ArchRule noHttpClientsToOtherServices = noClasses().that().resideInAPackage("..inventory..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web.client..",
                    "org.springframework.web.reactive.function.client..", "java.net.http..", "feign..")
            .as("no REST between services (C-02): integrate through RabbitMQ");
}
