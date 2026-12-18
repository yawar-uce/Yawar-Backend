package ec.yawar.distribution;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Hexagonal rules of YAW-DOC-07 §7.4, checked on every build. */
@AnalyzeClasses(packages = "ec.yawar.distribution", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkCode = noClasses().that().resideInAPackage("..distribution.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.persistence..",
                    "org.hibernate..", "ec.yawar.platform..")
            .as("the domain is plain Java: no Spring, JPA or platform imports")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule domainDoesNotSeeOuterLayers = noClasses().that().resideInAPackage("..distribution.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..distribution.application..",
                    "..distribution.infrastructure..", "..distribution.interfaces..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule applicationDoesNotSeeAdapters = noClasses()
            .that().resideInAPackage("..distribution.application..")
            .should().dependOnClassesThat().resideInAnyPackage("..distribution.infrastructure..",
                    "..distribution.interfaces..", "jakarta.persistence..", "org.hibernate..",
                    "org.springframework.amqp..", "org.springframework.jdbc..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule restAdapterDoesNotSeeOtherAdapters = noClasses()
            .that().resideInAPackage("..distribution.interfaces..")
            .should().dependOnClassesThat().resideInAPackage("..distribution.infrastructure..")
            .as("controllers talk to use cases, never to persistence or messaging adapters")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule jpaStaysInThePersistenceAdapter = noClasses()
            .that().resideOutsideOfPackage("..distribution.infrastructure.persistence..")
            .should().dependOnClassesThat().resideInAnyPackage("jakarta.persistence..", "org.hibernate..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule noHttpClientsToOtherServices = noClasses().that().resideInAPackage("..distribution..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web.client..",
                    "org.springframework.web.reactive.function.client..", "java.net.http..", "feign..")
            .as("no REST between services (C-02): integrate through RabbitMQ")
            .allowEmptyShould(true);
}
