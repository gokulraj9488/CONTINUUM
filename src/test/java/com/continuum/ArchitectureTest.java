package com.continuum;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.app.EventProvenanceService;
import com.continuum.intelligence.app.FindingQueryService;
import com.tngtech.archunit.core.domain.JavaClass;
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

  // ---- Phase 3 modules: integration and intelligence
  // ------------------------------------------------------------------

  @ArchTest
  static final ArchRule platformAndMemoryDoNotKnowThePhase3Modules =
      noClasses()
          .that()
          .resideInAnyPackage("com.continuum.platform..", "com.continuum.memory..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("com.continuum.integration..", "com.continuum.intelligence..")
          .because(
              "dependencies point from change intelligence and integration towards memory and platform");

  @ArchTest
  static final ArchRule integrationDoesNotDependOnIntelligence =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.integration..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.intelligence..")
          .because("the two modules communicate through the outbox, not by calling each other");

  @ArchTest
  static final ArchRule intelligenceReachesIntegrationOnlyThroughEventProvenance =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.intelligence..")
          .should()
          .dependOnClassesThat(
              JavaClass.Predicates.resideInAPackage("com.continuum.integration..")
                  .and(
                      JavaClass.Predicates.belongToAnyOf(
                              EventProvenanceService.class, EventProvenanceService.EventRef.class)
                          .negate()))
          .because(
              "SEC-24 and P3-AC-08: rule evaluation has no code path to raw payloads; the only integration"
                  + " service it may use returns event identity and type, never payload");

  @ArchTest
  static final ArchRule newModulesUseOtherModulesThroughServicesNotPersistence =
      noClasses()
          .that()
          .resideInAnyPackage("com.continuum.integration..", "com.continuum.intelligence..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.memory.persistence..", "com.continuum.platform..internal..");

  @ArchTest
  static final ArchRule phase3DomainPackagesArePure =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.continuum.integration.domain..", "com.continuum.intelligence.domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.integration.app..",
              "com.continuum.integration.persistence..",
              "com.continuum.integration.api..",
              "com.continuum.intelligence.app..",
              "com.continuum.intelligence.persistence..",
              "com.continuum.intelligence.api..",
              "org.springframework.jdbc..",
              "org.springframework.web..",
              "java.net.http..");

  @ArchTest
  static final ArchRule phase3ControllersNeverTouchPersistence =
      noClasses()
          .that()
          .resideInAnyPackage("com.continuum.integration.api..", "com.continuum.intelligence.api..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.integration.persistence..",
              "com.continuum.intelligence.persistence..",
              "org.springframework.jdbc..",
              "javax.sql..");

  @ArchTest
  static final ArchRule payloadCryptographyIsPrivateToIntegration =
      noClasses()
          .that()
          .resideOutsideOfPackage("com.continuum.integration..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.integration.security..")
          .because("only the integration module encrypts, decrypts or authenticates raw events");

  @ArchTest
  static final ArchRule onlyTheRepositoryAndItsPayloadStoreTouchRawPayloads =
      noClasses()
          .that()
          .doNotHaveFullyQualifiedName(
              "com.continuum.integration.persistence.IntegrationRepository")
          .and()
          .doNotHaveFullyQualifiedName("com.continuum.integration.persistence.RawPayloadStore")
          .and()
          .doNotHaveFullyQualifiedName(
              "com.continuum.integration.persistence.RawPayloadStore$Sealed")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("com.continuum.integration.persistence.RawPayloadStore")
          .because(
              "SEC-24: the payload connection (a database role that can read encrypted payloads) is"
                  + " reachable through one class, used by one repository");

  @ArchTest
  static final ArchRule nothingOutsideIntegrationUsesThePayloadStoreOrItsPackage =
      noClasses()
          .that()
          .resideOutsideOfPackage("com.continuum.integration..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("com.continuum.integration.persistence.RawPayloadStore")
          .because(
              "rule evaluation and every other module have no path to raw payloads (P3-AC-08)");

  @ArchTest
  static final ArchRule secretsComeOnlyFromTheSecretProvider =
      noClasses()
          .that()
          .resideInAnyPackage("com.continuum.integration..", "com.continuum.intelligence..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("com.continuum.platform.secret.ConfiguredSecretProvider");

  @ArchTest
  static final ArchRule outboundHttpIsConfinedToWebhookDelivery =
      noClasses()
          .that()
          .haveNameNotMatching(".*WebhookHandlers[$]Deliver.*")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("java.net.http..")
          .because(
              "SSRF protection: one class makes outbound HTTP calls, after validating the destination");

  @ArchTest
  static final ArchRule webhookDeliveryNeverFollowsAnythingButTheValidatedDestination =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.continuum.platform..", "com.continuum.memory..", "com.continuum.integration..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("com.continuum.intelligence.app.WebhookDestinationPolicy");

  // ------------------------------------------------------------------
  // Phase 4: the investigation module
  // ------------------------------------------------------------------

  @ArchTest
  static final ArchRule noOtherModuleKnowsTheInvestigationModule =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.continuum.platform..",
              "com.continuum.memory..",
              "com.continuum.integration..",
              "com.continuum.intelligence..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.investigation..")
          .because(
              "investigations are created from findings and verified through connectors, so the dependency points one way");

  @ArchTest
  static final ArchRule investigationUsesOtherModulesOnlyThroughTheirServices =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.memory.persistence..",
              "com.continuum.platform..internal..",
              "com.continuum.intelligence.persistence..",
              "com.continuum.integration.persistence..",
              "com.continuum.integration.security..");

  @ArchTest
  static final ArchRule investigationReachesIntegrationAndIntelligenceThroughOneServiceEach =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation..")
          .should()
          .dependOnClassesThat(
              JavaClass.Predicates.resideInAnyPackage(
                      "com.continuum.integration..", "com.continuum.intelligence..")
                  .and(
                      JavaClass.Predicates.belongToAnyOf(
                              ConnectorService.class,
                              ConnectorService.ReadbackOutcome.class,
                              FindingQueryService.class,
                              FindingQueryService.FindingDetail.class,
                              FindingQueryService.VersionView.class,
                              FindingQueryService.FindingSummary.class)
                          .negate()))
          .because(
              "verification reads a connector through ConnectorService and findings through"
                  + " FindingQueryService; nothing else, and never raw payloads (P3-AC-08)");

  @ArchTest
  static final ArchRule aClaimCanNeverWriteAFact =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("com.continuum.memory.app.FactCommandService")
          .because(
              "FR-I-04 and domain invariant 2: only a connector read-back writes an observed fact, and it does so through ConnectorService");

  @ArchTest
  static final ArchRule investigationDomainIsPure =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation.domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.investigation.app..",
              "com.continuum.investigation.persistence..",
              "com.continuum.investigation.api..",
              "org.springframework..",
              "java.net.http..",
              "java.sql..");

  @ArchTest
  static final ArchRule investigationControllersNeverTouchPersistence =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation.api..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.investigation.persistence..", "org.springframework.jdbc..");

  @ArchTest
  static final ArchRule noAiCodePathCanTransitionAnInvestigation =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..ai..", "..llm..", "..enrichment..", "..modelprovider..")
          .because(
              "SEC-54: AI has no code path to any state transition, approval, verification or outcome");
}
