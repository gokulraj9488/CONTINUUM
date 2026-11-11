package com.continuum;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Module boundary and technology rules (ADR-001, ADR-010). These run on every build and fail it on
 * violation.
 *
 * <p>Modules: {@code platform} and {@code memory}. Each module publishes its top-level and
 * sub-package types and keeps implementation detail in {@code internal} or {@code persistence}
 * packages.
 */
@AnalyzeClasses(packages = "com.continuum", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  // ---- module direction
  // ----------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule platformDoesNotDependOnMemory =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.platform..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.memory..")
          .because("the platform module must not know about domain modules");

  @ArchTest
  static final ArchRule memoryDoesNotUsePlatformInternals =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.memory..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.platform..internal..")
          .because("modules use each other's published API only");

  // ---- internal packages are private to their own package tree
  // ---------------------------------------------

  @ArchTest static final ArchRule auditInternalsArePrivate = internalsArePrivate("audit");

  @ArchTest static final ArchRule authzInternalsArePrivate = internalsArePrivate("authz");

  @ArchTest static final ArchRule actorInternalsArePrivate = internalsArePrivate("actor");

  @ArchTest static final ArchRule outboxInternalsArePrivate = internalsArePrivate("outbox");

  private static ArchRule internalsArePrivate(String pkg) {
    return noClasses()
        .that()
        .resideOutsideOfPackage("com.continuum.platform." + pkg + "..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("com.continuum.platform." + pkg + ".internal..")
        .because(pkg + ".internal is implementation detail of the " + pkg + " package");
  }

  // ---- memory layering
  // -----------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule memoryDomainIsPure =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.memory.domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.memory.app..",
              "com.continuum.memory.persistence..",
              "com.continuum.memory.api..",
              "org.springframework.jdbc..",
              "org.springframework.web..")
          .because("domain rules are pure and independent of persistence and web");

  @ArchTest
  static final ArchRule persistenceDoesNotDependOnAppOrApi =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.memory.persistence..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("com.continuum.memory.app..", "com.continuum.memory.api..");

  @ArchTest
  static final ArchRule controllersNeverTouchPersistence =
      noClasses()
          .that()
          .resideInAnyPackage("com.continuum.memory.api..", "com.continuum.platform.api..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.memory.persistence..", "org.springframework.jdbc..", "javax.sql..")
          .because(
              "controllers call application services; they never write to the database directly (WP6)");

  @ArchTest
  static final ArchRule appServicesDoNotDependOnWebLayer =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.memory.app..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.memory.api..");

  // ---- technology rules
  // ----------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule noOrmAnywhere =
      noClasses()
          .that()
          .resideInAPackage("com.continuum..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "jakarta.persistence..",
              "javax.persistence..",
              "org.hibernate..",
              "org.springframework.data..")
          .because("ADR-010: explicit SQL only; no JPA or Hibernate");

  @ArchTest
  static final ArchRule noInMemoryDatabases =
      noClasses()
          .that()
          .resideInAPackage("com.continuum..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.h2..", "org.hsqldb..", "org.apache.derby..");
}
