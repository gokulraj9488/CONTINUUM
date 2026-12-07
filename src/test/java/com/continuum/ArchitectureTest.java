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
          .resideInAnyPackage(
              "com.continuum.integration..",
              "com.continuum.intelligence..",
              "com.continuum.enrichment..",
              "com.continuum.platform.ai..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("com.continuum.platform.secret.ConfiguredSecretProvider");

  @ArchTest
  static final ArchRule outboundHttpIsConfinedToWebhookDelivery =
      noClasses()
          .that()
          .haveNameNotMatching(".*WebhookHandlers[$]Deliver.*")
          .and()
          .doNotHaveFullyQualifiedName("com.continuum.platform.ai.provider.ModelHttpClient")
          .and()
          .doNotHaveFullyQualifiedName("com.continuum.platform.identity.OidcService")
          .and()
          .doNotHaveFullyQualifiedName("com.continuum.assurance.source.EntraIdSnapshotSource")
          .and()
          .doNotHaveFullyQualifiedName("com.continuum.assurance.source.SnapshotSourceConfig")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("java.net.http..")
          .because(
              "SSRF protection: webhook delivery (validated destinations), the model HTTP client (A6:"
                  + " one configured host per provider, HTTPS, no redirects), federated sign-in (issuers"
                  + " configured by the operator only, HTTPS, no redirects) and the read-only Entra source"
                  + " (AP-3 M4: endpoints are deployment configuration, never tenant input; HTTPS except"
                  + " loopback; no redirects; paging links must stay on the configured host) are the only"
                  + " outbound HTTP");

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

  // ------------------------------------------------------------------
  // Phase 5: AI enrichment (ADR-020 to ADR-022, rules A1 to A9)
  // ------------------------------------------------------------------

  @ArchTest static final ArchRule aiPolicyInternalsArePrivate = internalsArePrivate("ai.policy");

  /**
   * A1: domain code reaches models only through the gateway; only the gateway reaches providers.
   */
  @ArchTest
  static final ArchRule onlyEnrichmentUsesTheModelGateway =
      noClasses()
          .that()
          .resideOutsideOfPackages("com.continuum.enrichment..", "com.continuum.platform.ai..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.platform.ai.gateway..")
          .because(
              "A1: the model gateway (policy, kill switches, budget) is the only way to a model");

  @ArchTest
  static final ArchRule onlyTheGatewayUsesProviders =
      noClasses()
          .that()
          .resideOutsideOfPackages(
              "com.continuum.platform.ai.gateway..", "com.continuum.platform.ai.provider..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.platform.ai.provider..")
          .because("A1, A8: provider adapters are reached only through the gateway");

  /** A2: rules, findings, memory, integration and workflows never read AI output. */
  @ArchTest
  static final ArchRule nothingDependsOnEnrichment =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.continuum.platform..",
              "com.continuum.memory..",
              "com.continuum.integration..",
              "com.continuum.intelligence..",
              "com.continuum.investigation..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.enrichment..")
          .because("A2, ADR-022: the rule engine and the workflows never see AI output");

  @ArchTest
  static final ArchRule domainModulesDoNotUseAi =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.continuum.memory..",
              "com.continuum.integration..",
              "com.continuum.intelligence..",
              "com.continuum.investigation..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.platform.ai..")
          .because("ADR-022: deterministic rules and workflows have no AI dependency");

  /** A3: enrichment has no path to connectors or raw events. */
  @ArchTest
  static final ArchRule enrichmentDoesNotUseIntegration =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.enrichment..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.integration..")
          .because("A3, SEC-24: no path to connectors or raw payloads");

  /**
   * A4 (P5-AC-03, no code path): enrichment uses other domain modules only through read-only
   * classes. No write service (facts, entities, evidence registration, findings, rules,
   * investigations, actions, approvals, verification, outcomes) is reachable.
   */
  @ArchTest
  static final ArchRule enrichmentReadsOtherModulesThroughReadOnlyClassesOnly =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.enrichment..")
          .should()
          .dependOnClassesThat(
              JavaClass.Predicates.resideInAnyPackage(
                      "com.continuum.memory..",
                      "com.continuum.intelligence..",
                      "com.continuum.investigation..")
                  .and(
                      JavaClass.Predicates.resideInAPackage("com.continuum.memory.domain..")
                          .negate())
                  .and(
                      JavaClass.Predicates.belongToAnyOf(
                              com.continuum.memory.app.MemoryQueryService.class,
                              com.continuum.memory.app.EvidenceService.class,
                              com.continuum.memory.app.PredicateCatalogueService.class,
                              FindingQueryService.class,
                              com.continuum.investigation.app.InvestigationReadService.class,
                              com.continuum.investigation.app.InvestigationViews.class)
                          .negate()))
          .because("A4, SEC-54: AI has no code path to any command of another module");

  @ArchTest
  static final ArchRule enrichmentNeverRegistersEvidence =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.enrichment..")
          .should()
          .callMethod(
              com.continuum.memory.app.EvidenceService.class,
              "register",
              com.continuum.platform.actor.CommandContext.class,
              com.continuum.memory.app.EvidenceService.RegisterEvidence.class)
          .because("A4: the AI reads evidence metadata; it never registers evidence");

  /** A5: the enrichment domain (aliases, validation, scoring) is pure. */
  @ArchTest
  static final ArchRule enrichmentDomainIsPure =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.enrichment.domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework..",
              "java.sql..",
              "javax.sql..",
              "java.net.http..",
              "com.continuum.enrichment.app..",
              "com.continuum.enrichment.persistence..",
              "com.continuum.enrichment.api..",
              "com.continuum.platform.ai.gateway..",
              "com.continuum.platform.ai.provider..");

  @ArchTest
  static final ArchRule providersKnowNoTenantDataOrDomain =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.platform.ai.provider..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.memory..",
              "com.continuum.intelligence..",
              "com.continuum.investigation..",
              "com.continuum.integration..",
              "com.continuum.enrichment..",
              "com.continuum.platform.tenancy..",
              "org.springframework.jdbc..",
              "javax.sql..")
          .because("A5: a provider adapter has no tenant context, no database and no domain types");

  @ArchTest
  static final ArchRule enrichmentControllersNeverTouchPersistence =
      noClasses()
          .that()
          .resideInAnyPackage("com.continuum.enrichment.api..", "com.continuum.platform.ai.api..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.enrichment.persistence..",
              "com.continuum.platform.ai.policy.internal..",
              "org.springframework.jdbc..");

  /** A8: concrete adapters and the HTTP client are package-private; only the stub is public. */
  @ArchTest
  static final ArchRule providerAdaptersArePackagePrivate =
      com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
          .that()
          .resideInAPackage("com.continuum.platform.ai.provider..")
          .and()
          .haveSimpleNameEndingWith("ModelProvider")
          .and()
          .doNotHaveSimpleName("StubModelProvider")
          .and()
          .areNotInterfaces()
          .should()
          .notBePublic()
          .because("A8: only the gateway obtains a provider, through the registry");

  @ArchTest
  static final ArchRule modelHttpClientIsPackagePrivate =
      com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
          .that()
          .haveFullyQualifiedName("com.continuum.platform.ai.provider.ModelHttpClient")
          .should()
          .notBePublic();

  // ---- AP-2: the assurance bounded context ------------------------------------------------

  @ArchTest
  static final ArchRule assuranceDomainIsPureAndDeterministic =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.assurance.domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.assurance.app..",
              "com.continuum.assurance.persistence..",
              "com.continuum.assurance.api..",
              "org.springframework..",
              "java.sql..",
              "javax.sql..",
              "java.net..",
              "com.continuum.platform..")
          .because("the engine and the control tests are pure: same inputs, same results, no I/O");

  @ArchTest
  static final ArchRule assuranceApiDoesNotTouchTheDatabase =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.assurance.api..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.assurance.persistence..", "org.springframework.jdbc..", "javax.sql..");

  @ArchTest
  static final ArchRule onlyAssurancePersistenceUsesDataSources =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.assurance..")
          .and()
          .resideOutsideOfPackage("com.continuum.assurance.persistence..")
          .and()
          .doNotHaveFullyQualifiedName("com.continuum.assurance.app.AssuranceConfig")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("javax.sql.DataSource")
          .because("the payload connection is reachable only through the evidence store");

  @ArchTest
  static final ArchRule nothingOutsideAssuranceUsesTheEvidenceStore =
      noClasses()
          .that()
          .resideOutsideOfPackage("com.continuum.assurance..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.assurance.persistence..")
          .because("evidence is read and written only by the assurance module");

  @ArchTest
  static final ArchRule assuranceHasNoAiAndNoOtherModulesInternals =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.assurance..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.platform.ai..",
              "com.continuum.enrichment..",
              "com.continuum.integration..",
              "com.continuum.intelligence..",
              "com.continuum.memory..")
          .because("AP-2 is deterministic: no AI, and no coupling to other modules' internals");

  /**
   * AP-3 M3: assurance findings are investigated through the investigation module's service (one
   * lifecycle, no parallel one). The dependency runs one way only.
   */
  /**
   * AP-3 (ADR-033): the AI gateway sees an assurance case only as an ordinary investigation. It has
   * no path to assurance runs, verdicts, reviews or evidence, so it cannot influence them.
   */
  @ArchTest
  static final ArchRule enrichmentHasNoPathToAssurance =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.enrichment..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.assurance..")
          .because("AI explanations never touch deterministic assurance results");

  @ArchTest
  static final ArchRule investigationDoesNotDependOnAssurance =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.investigation..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.continuum.assurance..")
          .because("the investigation module is generic; assurance uses it, never the reverse");

  @ArchTest
  static final ArchRule assuranceUsesInvestigationOnlyThroughItsServices =
      noClasses()
          .that()
          .resideInAPackage("com.continuum.assurance..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.continuum.investigation.persistence..", "com.continuum.investigation.domain..")
          .because(
              "assurance may call the investigation services, not its tables or lifecycle internals");
}
