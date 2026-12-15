package com.continuum.investigation.app;

import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.FindingQueryService.FindingDetail;
import com.continuum.intelligence.app.FindingQueryService.VersionView;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.ActionRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequirementRow;
import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * The full evidentiary record of one investigation as JSON (FR-I-15, P4-AC-10), shaped by the
 * published schema {@code docs/api/investigation-export.schema.json}. It is built from the
 * insert-only tables, so it contains the whole history including earlier closures. Every piece of
 * evidence the record cites (by findings, claims and attestations) is listed with its hash, and the
 * document carries a hash of its own content so an auditor can detect a change.
 */
@Service
public class InvestigationExportService {

  public static final String SCHEMA_VERSION = "1";

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final FindingQueryService findings;
  private final EvidenceService evidence;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;

  public InvestigationExportService(
      InvestigationRepository repository,
      InvestigationSupport support,
      FindingQueryService findings,
      EvidenceService evidence,
      TenantTransactions transactions,
      AuthorisationService authorisation) {
    this.repository = repository;
    this.support = support;
    this.findings = findings;
    this.evidence = evidence;
    this.transactions = transactions;
    this.authorisation = authorisation;
  }

  /**
   * The same record rendered as a PDF for auditors (FR-I-15). The PDF states the record's content
   * hash; the JSON export stays the authoritative form. Returned as JSON so the API stays uniformly
   * JSON and contract-validated: the bytes are base64-encoded with their own SHA-256.
   */
  public record PdfExport(
      String fileName,
      String mediaType,
      String recordContentHash,
      String sha256,
      int sizeBytes,
      String contentBase64) {}

  public PdfExport exportPdf(CommandContext ctx, UUID investigationId) {
    JsonNode document = export(ctx, investigationId);
    byte[] pdf = InvestigationPdfRenderer.render(document);
    String sha256;
    try {
      sha256 =
          HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(pdf));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
    return new PdfExport(
        "investigation-" + investigationId + ".pdf",
        "application/pdf",
        document.path("contentHash").asString(),
        sha256,
        pdf.length,
        java.util.Base64.getEncoder().encodeToString(pdf));
  }

  public JsonNode export(CommandContext ctx, UUID investigationId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_EXPORT);
          var inv =
              repository
                  .findInvestigation(investigationId)
                  .orElseThrow(() -> new NotFoundException("Investigation not found"));
          Set<UUID> evidenceIds = new LinkedHashSet<>();
          Map<String, Object> body = new LinkedHashMap<>();
          body.put("schemaVersion", SCHEMA_VERSION);
          body.put("investigation", support.treeOf(support.view(investigationId, null, false)));
          body.put("versions", support.treeOf(repository.versions(investigationId)));
          body.put("states", support.treeOf(repository.states(investigationId)));
          body.put(
              "timeline",
              support.treeOf(
                  repository.events(investigationId, null).stream()
                      .map(
                          e ->
                              new com.continuum.investigation.app.InvestigationViews.EventView(
                                  e.seq(),
                                  e.kind(),
                                  e.actorId(),
                                  e.recordedAt(),
                                  support.tree(e.payloadJson())))
                      .toList()));

          List<Object> findingDocs = new ArrayList<>();
          for (UUID findingId : repository.findingsOf(investigationId)) {
            FindingDetail f = findings.getWithinCommand(ctx, findingId);
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("findingId", findingId);
            doc.put("ruleKey", f.summary().ruleKey());
            doc.put("findingType", f.summary().findingType());
            doc.put("rootEntityId", f.summary().rootEntityId());
            List<Object> versions = new ArrayList<>();
            for (VersionView v : f.versions()) {
              evidenceIds.addAll(v.evidenceIds());
              Map<String, Object> vd = new LinkedHashMap<>();
              vd.put("version", v.version());
              vd.put("assessment", v.assessment());
              vd.put("severity", v.severity());
              vd.put("recordedAt", v.recordedAt());
              vd.put("supportingFactIds", v.supportingFactIds());
              vd.put("evidenceIds", v.evidenceIds());
              versions.add(vd);
            }
            doc.put("versions", versions);
            findingDocs.add(doc);
          }
          body.put("findings", support.treeOf(findingDocs));

          List<Object> actionDocs = new ArrayList<>();
          for (ActionRow a : repository.actionsOf(investigationId, null)) {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("action", support.actionView(a, null));
            doc.put("states", repository.actionStates(a.actionId()));
            var claims = repository.claimsOf(a.actionId());
            claims.forEach(c -> evidenceIds.addAll(c.evidenceIds()));
            doc.put("claims", claims);
            actionDocs.add(doc);
          }
          body.put("actions", support.treeOf(actionDocs));

          List<Object> approvals = new ArrayList<>();
          for (var r : repository.requestsOf(investigationId)) {
            approvals.add(support.requestView(r));
          }
          body.put("approvals", support.treeOf(approvals));

          List<Object> requirements = new ArrayList<>();
          for (RequirementRow r : repository.requirementsOf(investigationId, null)) {
            var view = support.requirementView(r, null);
            for (var result : view.results()) {
              JsonNode ids = result.evidence().path("evidenceIds");
              for (JsonNode id : ids) {
                evidenceIds.add(UUID.fromString(id.asString()));
              }
            }
            requirements.add(view);
          }
          body.put("requirements", support.treeOf(requirements));
          body.put(
              "outcomes", support.treeOf(support.view(investigationId, null, false).outcomes()));

          List<Object> evidenceDocs = new ArrayList<>();
          for (UUID id : evidenceIds) {
            EvidenceView e = evidence.getWithinCommand(ctx, id);
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("evidenceId", e.evidenceId());
            doc.put("evidenceType", e.evidenceType());
            doc.put("title", e.title());
            doc.put("contentHash", e.declaredContentHash());
            doc.put("hashVerified", e.hashVerified());
            doc.put("capturedAt", e.capturedAt());
            evidenceDocs.add(doc);
          }
          body.put("evidence", support.treeOf(evidenceDocs));

          JsonNode bodyTree = support.treeOf(body);
          String contentHash =
              HexFormat.of().formatHex(InvestigationSupport.canonicalHash(bodyTree));
          Map<String, Object> out = new LinkedHashMap<>();
          out.put("title", inv.title());
          out.put("exportedAt", support.now());
          out.put("contentHash", contentHash);
          out.put("record", bodyTree);
          return support.treeOf(out);
        });
  }
}
