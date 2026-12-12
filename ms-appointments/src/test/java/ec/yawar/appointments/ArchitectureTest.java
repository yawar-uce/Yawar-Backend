package ec.yawar.appointments;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Hexagonal rules of YAW-DOC-07 §7.4, checked on every build. */
@AnalyzeClasses(packages = "ec.yawar.appointments", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkCode = noClasses().that().resideInAPackage("..appointments.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.persistence..",
                    "org.hibernate..", "ec.yawar.platform..")
            .allowEmptyShould(true)
            .as("the domain is plain Java: no Spring, JPA or platform imports");

    @ArchTest
    static final ArchRule domainDoesNotSeeOuterLayers = noClasses().that().resideInAPackage("..appointments.domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..appointments.application..",
                    "..appointments.infrastructure..", "..appointments.interfaces..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule applicationDoesNotSeeAdapters = noClasses()
            .that().resideInAPackage("..appointments.application..")
            .should().dependOnClassesThat().resideInAnyPackage("..appointments.infrastructure..",
                    "..appointments.interfaces..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule noHttpClientsToOtherServices = noClasses().that().resideInAPackage("..appointments..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web.client..",
                    "org.springframework.web.reactive.function.client..", "java.net.http..", "feign..")
            .as("no REST between services (C-02): integrate through RabbitMQ");
}
