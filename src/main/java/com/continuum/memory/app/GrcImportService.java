package com.continuum.memory.app;

import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.FactCommandService.RecordFactResult;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.PredicateDef;
import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.EvidenceRepository;
import com.continuum.memory.persistence.PredicateRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.authz.AuthzContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * FR-M-12: imports the customer's existing obligations, policies, controls and risks from a
 * structured file (CSV or JSON) into memory, with the file retained as provenance.
 *
 * <p>What an import is, and is not:
 *
 * <ul>
 *   <li>Every value becomes an ASSERTED fact attributed to the person who imported the file (the
 *       same basis as entering it by hand). A file is a statement by its author, not an observation
 *       of a system, so an import never creates an OBSERVED fact and never outranks a source.
 *   <li>The file is registered once as evidence with its SHA-256, and every fact cites it and names
 *       the row it came from, so each value can be traced to the file and the row.
 *   <li>It is one audited command: either the whole file is recorded or nothing is.
 *   <li>Importing the same file again changes nothing. A changed file supersedes the importer's
 *       earlier values through the normal supersession rules; history is kept.
 *   <li>Only GRC object types are accepted, and no predicate that holds personal data.
 *   <li>A dry run validates the whole file and writes nothing.
 * </ul>
 */
@Service
public class GrcImportService {

  public static final String SOURCE_KEY = "file-import";
  static final int MAX_CONTENT_CHARS = 512 * 1024;
  static final int MAX_RECORDS = 500;
  static final Set<String> TYPES = Set.of("OBLIGATION", "POLICY", "CONTROL", "RISK");

  /** Relationships between imported objects, as the predicate catalogue defines them. */
  static final Map<String, String[]> RELATIONSHIPS =
      Map.of(
          "satisfies", new String[] {"POLICY", "OBLIGATION"},
          "implements", new String[] {"CONTROL", "POLICY"},
          "mitigates", new String[] {"CONTROL", "RISK"});

  private static final Pattern REF = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}");
  private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 ._()-]{0,199}");

  public record ImportCommand(String fileName, String format, String content, Boolean dryRun) {}

  public record ImportedRecord(
      String ref, String type, UUID entityId, boolean existed, int attributes, int relationships) {}

  public record ImportResult(
      String fileName,
      String sha256,
      boolean dryRun,
      UUID evidenceId,
      int records,
      int entitiesCreated,
      int entitiesExisting,
      int factsRecorded,
      int factsUnchanged,
      List<ImportedRecord> items) {}

  /** One row of the file after parsing. */
  record Row(
      int line,
      String ref,
      String type,
      Map<String, String> attributes,
      Map<String, List<String>> relationships) {}

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final EvidenceRepository evidenceRepository;
  private final PredicateRepository predicates;
  private final EvidenceService evidence;
  private final FactCommandService facts;
  private final JsonMapper json;
  private final Clock clock;

  public GrcImportService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      EntityRepository entities,
      EvidenceRepository evidenceRepository,
      PredicateRepository predicates,
      EvidenceService evidence,
      FactCommandService facts,
      JsonMapper json,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.entities = entities;
    this.evidenceRepository = evidenceRepository;
    this.predicates = predicates;
    this.evidence = evidence;
    this.facts = facts;
    this.json = json;
    this.clock = clock;
  }

  public ImportResult importFile(CommandContext ctx, ImportCommand cmd) {
    if (cmd == null || cmd.content() == null || cmd.content().isBlank()) {
      throw new ValidationException("IMPORT_CONTENT_REQUIRED", "The file content is required");
    }
    if (cmd.content().length() > MAX_CONTENT_CHARS) {
      throw new ValidationException(
          "IMPORT_TOO_LARGE", "The file is larger than " + MAX_CONTENT_CHARS + " characters");
    }
    if (cmd.fileName() == null || !FILE_NAME.matcher(cmd.fileName()).matches()) {
      throw new ValidationException(
          "IMPORT_FILE_NAME_INVALID",
          "fileName is 1 to 200 letters, digits, spaces, dots, hyphens, underscores or brackets");
    }
    String format = cmd.format() == null ? "" : cmd.format().toUpperCase(java.util.Locale.ROOT);
    List<Row> rows =
        switch (format) {
          case "CSV" -> parseCsv(cmd.content());
          case "JSON" -> parseJson(cmd.content());
          default ->
              throw new ValidationException("IMPORT_FORMAT_INVALID", "format is CSV or JSON");
        };
    String sha256 = sha256(cmd.content());
    boolean dryRun = cmd.dryRun() != null && cmd.dryRun();
    if (dryRun) {
      return transactions.executeReadOnly(
          ctx.tenantId(),
          () -> {
            requireRights(ctx);
            validate(rows);
            return summary(cmd.fileName(), sha256, true, null, rows, 0, 0);
          });
    }
    return runner.execute(
        ctx,
        "memory.import.grc",
        scope -> {
          requireRights(ctx);
          validate(rows);
          scope.detail("fileName", cmd.fileName());
          scope.detail("sha256", sha256);
          scope.detail("format", format);
          return write(ctx, scope, cmd.fileName(), format, cmd.content(), sha256, rows);
        });
  }

  private void requireRights(CommandContext ctx) {
    authorisation.require(ctx, Action.ENTITY_CREATE);
    authorisation.require(ctx, Action.EVIDENCE_REGISTER);
    authorisation.require(
        ctx,
        Action.FACT_WRITE,
        AuthzContext.forFactWrite(
            Basis.ASSERTED.name(), com.continuum.memory.domain.SourceRelationship.MANUAL));
  }

  // ------------------------------------------------------------------ write

  private ImportResult write(
      CommandContext ctx,
      CommandScope scope,
      String fileName,
      String format,
      String content,
      String sha256,
      List<Row> rows) {
    byte[] hash = HexFormat.of().parseHex(sha256);
    // The file itself is retained (FR-M-11): sealed, with the digest computed by CONTINUUM, so the
    // evidence every imported value cites can be read back and re-verified.
    UUID evidenceId =
        evidenceRepository
            .findBySourceAndHash(SOURCE_KEY, hash)
            .orElseGet(
                () ->
                    evidence
                        .registerWithContentWithinCommand(
                            ctx,
                            new EvidenceService.RetainEvidence(
                                new RegisterEvidence(
                                    "DOCUMENT",
                                    "GRC import: " + fileName,
                                    "File imported into memory; each imported value cites this file and its row",
                                    SOURCE_KEY,
                                    fileName,
                                    sha256,
                                    TimeSupport.now(clock),
                                    "STANDARD",
                                    "LOW",
                                    null),
                                "CSV".equals(format) ? "text/csv" : "application/json",
                                content.getBytes(StandardCharsets.UTF_8)),
                            scope)
                        .evidenceId());
    // Imported values are valid from when the file was first imported (the evidence's capture
    // time), so importing the identical file again yields identical facts and changes nothing.
    java.time.Instant validFrom = evidenceRepository.find(evidenceId).orElseThrow().capturedAt();
    Map<String, UUID> ids = new LinkedHashMap<>();
    int created = 0;
    int existing = 0;
    List<ImportedRecord> items = new ArrayList<>();
    for (Row r : rows) {
      UUID id = entityIdFor(r.type(), r.ref());
      var found = entities.find(id);
      if (found.isPresent()) {
        if (!found.get().type().equals(r.type())) {
          throw new ConflictException(
              "ENTITY_ID_IN_USE", "Row " + r.ref() + ": the identifier is used by another type");
        }
        existing++;
      } else {
        entities.insertIfAbsent(
            id, r.type(), TimeSupport.now(clock), ctx.actor().id(), scope.commandId());
        created++;
      }
      ids.put(r.ref(), id);
      items.add(
          new ImportedRecord(
              r.ref(),
              r.type(),
              id,
              found.isPresent(),
              r.attributes().size(),
              r.relationships().values().stream().mapToInt(List::size).sum()));
    }
    int recorded = 0;
    int unchanged = 0;
    for (Row r : rows) {
      UUID subject = ids.get(r.ref());
      for (var a : r.attributes().entrySet()) {
        RecordFactResult res =
            facts.recordWithinCommand(
                ctx,
                fact(
                    subject,
                    a.getKey(),
                    null,
                    a.getValue(),
                    validFrom,
                    sha256,
                    fileName,
                    r,
                    evidenceId),
                scope);
        if (res.duplicate()) {
          unchanged++;
        } else {
          recorded++;
        }
      }
      for (var rel : r.relationships().entrySet()) {
        for (String target : rel.getValue()) {
          RecordFactResult res =
              facts.recordWithinCommand(
                  ctx,
                  fact(
                      subject,
                      rel.getKey(),
                      ids.get(target),
                      null,
                      validFrom,
                      sha256,
                      fileName,
                      r,
                      evidenceId),
                  scope);
          if (res.duplicate()) {
            unchanged++;
          } else {
            recorded++;
          }
        }
      }
    }
    // The audit record describes the import as a whole, not its last fact.
    for (String k :
        List.of(
            "factId",
            "entityId",
            "predicate",
            "authorisationRef",
            "contentHash",
            "supersededFactIds",
            "conflictingFactIds",
            "evidenceCount",
            "dependencyCount",
            "basis",
            "sourceSystemKey",
            "evidenceType",
            "hasDeclaredHash")) {
      scope.removeDetail(k);
    }
    scope.outcome(AuditOutcome.SUCCESS);
    scope.detail("evidenceId", evidenceId);
    scope.detail("records", rows.size());
    scope.detail("entitiesCreated", created);
    scope.detail("factsRecorded", recorded);
    scope.detail("factsUnchanged", unchanged);
    return new ImportResult(
        fileName,
        sha256,
        false,
        evidenceId,
        rows.size(),
        created,
        existing,
        recorded,
        unchanged,
        items);
  }

  private RecordFactCommand fact(
      UUID subject,
      String predicate,
      UUID object,
      String value,
      java.time.Instant validFrom,
      String sha256,
      String fileName,
      Row r,
      UUID evidenceId) {
    String idempotency =
        "grc-import:"
            + sha256(
                sha256 + "|" + r.ref() + "|" + predicate + "|" + (object == null ? "" : object));
    String sourceRef = fileName + "#" + r.ref();
    if (sourceRef.length() > 500) {
      sourceRef = sourceRef.substring(0, 500);
    }
    return new RecordFactCommand(
        subject,
        predicate,
        object,
        value,
        validFrom,
        null,
        Basis.ASSERTED,
        null,
        null,
        null,
        sourceRef,
        idempotency,
        List.of(evidenceId),
        List.of());
  }

  /** The same type and reference always name the same entity in a tenant, so re-imports align. */
  static UUID entityIdFor(String type, String ref) {
    return UUID.nameUUIDFromBytes(
        ("continuum:grc-import:" + TenantContext.require() + ":" + type + ":" + ref)
            .getBytes(StandardCharsets.UTF_8));
  }

  // ------------------------------------------------------------------ validation

  /** Checks the whole file before anything is written; the first problem names its row. */
  private void validate(List<Row> rows) {
    if (rows.isEmpty()) {
      throw new ValidationException("IMPORT_EMPTY", "The file contains no records");
    }
    if (rows.size() > MAX_RECORDS) {
      throw new ValidationException(
          "IMPORT_TOO_MANY_RECORDS", "A file holds at most " + MAX_RECORDS + " records");
    }
    Map<String, String> typeOf = new LinkedHashMap<>();
    for (Row r : rows) {
      if (r.ref() == null || !REF.matcher(r.ref()).matches()) {
        throw rowError(r, "ref is 1 to 64 letters, digits, dots, colons, hyphens or underscores");
      }
      if (r.type() == null || !TYPES.contains(r.type())) {
        throw rowError(r, "type is one of OBLIGATION, POLICY, CONTROL, RISK");
      }
      if (typeOf.put(r.ref(), r.type()) != null) {
        throw rowError(r, "ref " + r.ref() + " appears more than once");
      }
    }
    for (Row r : rows) {
      for (var a : r.attributes().entrySet()) {
        PredicateDef def =
            predicates
                .find(a.getKey(), r.type(), null)
                .filter(d -> d.kind() == FactKind.ATTRIBUTE)
                .orElseThrow(
                    () -> rowError(r, "'" + a.getKey() + "' is not an attribute of " + r.type()));
        if (def.personalData()) {
          throw rowError(r, "'" + a.getKey() + "' holds personal data and cannot be imported");
        }
        if (a.getValue().length() > 4000) {
          throw rowError(r, "'" + a.getKey() + "' is longer than 4000 characters");
        }
      }
      for (var rel : r.relationships().entrySet()) {
        String[] ends = RELATIONSHIPS.get(rel.getKey());
        if (ends == null || !ends[0].equals(r.type())) {
          throw rowError(r, "'" + rel.getKey() + "' is not a relationship of " + r.type());
        }
        for (String target : rel.getValue()) {
          String targetType = typeOf.get(target);
          if (targetType == null) {
            throw rowError(r, rel.getKey() + " names " + target + ", which is not in the file");
          }
          if (!targetType.equals(ends[1])) {
            throw rowError(
                r,
                rel.getKey()
                    + " must name a "
                    + ends[1]
                    + ", but "
                    + target
                    + " is a "
                    + targetType);
          }
        }
      }
    }
  }

  private static ValidationException rowError(Row r, String message) {
    String where = r.ref() != null && !r.ref().isBlank() ? r.ref() : "line " + r.line();
    return new ValidationException("IMPORT_ROW_INVALID", "Row " + where + ": " + message);
  }

  private ImportResult summary(
      String fileName,
      String sha256,
      boolean dryRun,
      UUID evidenceId,
      List<Row> rows,
      int recorded,
      int unchanged) {
    int existing = 0;
    List<ImportedRecord> items = new ArrayList<>();
    for (Row r : rows) {
      UUID id = entityIdFor(r.type(), r.ref());
      boolean exists = entities.find(id).isPresent();
      if (exists) {
        existing++;
      }
      items.add(
          new ImportedRecord(
              r.ref(),
              r.type(),
              id,
              exists,
              r.attributes().size(),
              r.relationships().values().stream().mapToInt(List::size).sum()));
    }
    return new ImportResult(
        fileName,
        sha256,
        dryRun,
        evidenceId,
        rows.size(),
        rows.size() - existing,
        existing,
        recorded,
        unchanged,
        items);
  }

  // ------------------------------------------------------------------ parsing

  /**
   * JSON: {@code
   * {"records":[{"ref","type","attributes":{..},"relationships":{"implements":[..]}}]}}.
   */
  List<Row> parseJson(String content) {
    JsonNode root;
    try {
      root = json.readTree(content);
    } catch (RuntimeException e) {
      throw new ValidationException("IMPORT_PARSE_ERROR", "The file is not valid JSON");
    }
    JsonNode records = root == null ? null : root.get("records");
    if (records == null || !records.isArray()) {
      throw new ValidationException(
          "IMPORT_PARSE_ERROR", "The JSON file needs a \"records\" array");
    }
    List<Row> rows = new ArrayList<>();
    int n = 0;
    for (JsonNode r : records) {
      n++;
      if (rows.size() >= MAX_RECORDS) {
        throw new ValidationException(
            "IMPORT_TOO_MANY_RECORDS", "A file holds at most " + MAX_RECORDS + " records");
      }
      Map<String, String> attributes = new LinkedHashMap<>();
      for (var e : r.path("attributes").properties()) {
        if (e.getValue().isNull()) {
          continue;
        }
        String v = e.getValue().isString() ? e.getValue().asString() : e.getValue().toString();
        if (!v.isBlank()) {
          attributes.put(e.getKey(), v.strip());
        }
      }
      Map<String, List<String>> relationships = new LinkedHashMap<>();
      for (var e : r.path("relationships").properties()) {
        List<String> targets = new ArrayList<>();
        if (e.getValue().isArray()) {
          e.getValue().forEach(t -> targets.add(t.asString().strip()));
        } else if (e.getValue().isString()) {
          targets.add(e.getValue().asString().strip());
        }
        targets.removeIf(String::isBlank);
        if (!targets.isEmpty()) {
          relationships.put(e.getKey(), List.copyOf(new LinkedHashSet<>(targets)));
        }
      }
      rows.add(
          new Row(
              n,
              text(r.get("ref")),
              text(r.get("type")) == null
                  ? null
                  : text(r.get("type")).toUpperCase(java.util.Locale.ROOT),
              attributes,
              relationships));
    }
    return rows;
  }

  private static String text(JsonNode n) {
    return n == null || n.isNull() ? null : n.asString().strip();
  }

  /**
   * CSV with a header row: {@code ref}, {@code type}, then attribute columns named after predicates
   * (for example {@code title}, {@code identifier}, {@code status}) and relationship columns
   * ({@code satisfies}, {@code implements}, {@code mitigates}) holding refs separated by ";".
   */
  List<Row> parseCsv(String content) {
    List<List<String>> table = csv(content);
    if (table.isEmpty()) {
      throw new ValidationException("IMPORT_EMPTY", "The file contains no records");
    }
    List<String> header =
        table.get(0).stream().map(h -> h.strip().toLowerCase(java.util.Locale.ROOT)).toList();
    int refCol = header.indexOf("ref");
    int typeCol = header.indexOf("type");
    if (refCol < 0 || typeCol < 0) {
      throw new ValidationException(
          "IMPORT_PARSE_ERROR", "The CSV header needs the columns ref and type");
    }
    if (new LinkedHashSet<>(header).size() != header.size()) {
      throw new ValidationException("IMPORT_PARSE_ERROR", "The CSV header repeats a column");
    }
    List<Row> rows = new ArrayList<>();
    for (int i = 1; i < table.size(); i++) {
      List<String> cells = table.get(i);
      if (cells.stream().allMatch(String::isBlank)) {
        continue;
      }
      if (rows.size() >= MAX_RECORDS) {
        throw new ValidationException(
            "IMPORT_TOO_MANY_RECORDS", "A file holds at most " + MAX_RECORDS + " records");
      }
      if (cells.size() > header.size()) {
        throw new ValidationException(
            "IMPORT_PARSE_ERROR", "Line " + (i + 1) + " has more cells than the header");
      }
      Map<String, String> attributes = new LinkedHashMap<>();
      Map<String, List<String>> relationships = new LinkedHashMap<>();
      for (int c = 0; c < cells.size(); c++) {
        if (c == refCol || c == typeCol) {
          continue;
        }
        String v = cells.get(c).strip();
        if (v.isEmpty()) {
          continue;
        }
        String column = header.get(c);
        if (RELATIONSHIPS.containsKey(column)) {
          List<String> targets = new ArrayList<>();
          for (String t : v.split(";")) {
            if (!t.isBlank()) {
              targets.add(t.strip());
            }
          }
          relationships.put(column, List.copyOf(new LinkedHashSet<>(targets)));
        } else {
          attributes.put(column, v);
        }
      }
      String ref = refCol < cells.size() ? cells.get(refCol).strip() : null;
      String type =
          typeCol < cells.size()
              ? cells.get(typeCol).strip().toUpperCase(java.util.Locale.ROOT)
              : null;
      rows.add(new Row(i + 1, ref, type, attributes, relationships));
    }
    return rows;
  }

  /** RFC 4180: commas, double-quoted fields, "" for a quote, line breaks inside quotes. */
  static List<List<String>> csv(String content) {
    List<List<String>> out = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder cell = new StringBuilder();
    boolean quoted = false;
    String s = content.startsWith("﻿") ? content.substring(1) : content;
    for (int i = 0; i < s.length(); i++) {
      char ch = s.charAt(i);
      if (quoted) {
        if (ch == '"') {
          if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
            cell.append('"');
            i++;
          } else {
            quoted = false;
          }
        } else {
          cell.append(ch);
        }
      } else if (ch == '"' && cell.isEmpty()) {
        quoted = true;
      } else if (ch == ',') {
        row.add(cell.toString());
        cell.setLength(0);
      } else if (ch == '\n' || ch == '\r') {
        if (ch == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') {
          i++;
        }
        row.add(cell.toString());
        cell.setLength(0);
        out.add(row);
        row = new ArrayList<>();
      } else {
        cell.append(ch);
      }
    }
    if (quoted) {
      throw new ValidationException("IMPORT_PARSE_ERROR", "A quoted CSV field is not closed");
    }
    if (!cell.isEmpty() || !row.isEmpty()) {
      row.add(cell.toString());
      out.add(row);
    }
    return out;
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
