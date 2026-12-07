package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.DecisionRecord;
import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.AssuranceModel.IdentityRecord;
import com.continuum.assurance.domain.AssuranceModel.Issue;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parses and validates the documented synthetic CSV exports (docs/AP_2_IMPLEMENTATION_REPORT.md
 * §4).
 *
 * <p>No row is silently dropped: every rejected row yields an {@link Issue} with its row number and
 * a code. A key that appears twice with identical content is accepted once (a warning); a key that
 * appears twice with different content is conflicting: <b>neither</b> row is accepted, because
 * choosing one would invent an answer. A file with a missing required column is refused as a whole.
 */
public final class PopulationParser {

  public static final int MAX_ROWS = 50_000;
  public static final int MAX_FIELD = 200;

  private static final List<String> HR_COLUMNS =
      List.of("employee_id", "employment_status", "start_date", "end_date", "source_record_id");
  private static final List<String> HR_REQUIRED =
      List.of("employee_id", "employment_status", "start_date", "source_record_id");
  private static final List<String> ID_COLUMNS =
      List.of(
          "provider",
          "account_id",
          "employee_ref",
          "account_status",
          "privileged",
          "role",
          "source_record_id");
  private static final List<String> ID_REQUIRED =
      List.of("provider", "account_id", "account_status", "privileged", "source_record_id");
  public static final Set<String> KINDS = Set.of("HR", "IDENTITY", "REVIEW_DECISION");

  private static final List<String> DEC_COLUMNS =
      List.of(
          "campaign_ref",
          "provider",
          "account_id",
          "reviewer_ref",
          "decision",
          "decided_at",
          "source_record_id");
  private static final Set<String> DECISIONS = Set.of("CERTIFY", "REVOKE", "MODIFY");
  private static final Set<String> HR_STATUS = Set.of("ACTIVE", "TERMINATED", "ON_LEAVE");

  public record Parsed<T>(int rowsTotal, List<T> records, List<Issue> issues) {}

  private PopulationParser() {}

  public static Parsed<HrRecord> hr(String csv) {
    Table t = table(csv, HR_COLUMNS, HR_REQUIRED);
    List<Issue> issues = new ArrayList<>();
    Map<String, List<HrRecord>> byKey = new LinkedHashMap<>();
    for (Csv.Row r : t.rows) {
      String employee = value(t, r, "employee_id");
      String status = value(t, r, "employment_status").toUpperCase(Locale.ROOT);
      String start = value(t, r, "start_date");
      String end = value(t, r, "end_date");
      String source = value(t, r, "source_record_id");
      String bad =
          missing(
              r.number(),
              issues,
              "employee_id",
              employee,
              "employment_status",
              status,
              "start_date",
              start,
              "source_record_id",
              source);
      if (bad != null || tooLong(r.number(), issues, employee, status, start, end, source)) {
        continue;
      }
      if (!HR_STATUS.contains(status)) {
        issues.add(
            issue(
                r.number(),
                "INVALID_VALUE",
                "employment_status must be ACTIVE, TERMINATED or ON_LEAVE"));
        continue;
      }
      LocalDate s = date(r.number(), issues, "start_date", start);
      LocalDate e = end.isEmpty() ? null : date(r.number(), issues, "end_date", end);
      if (s == null || (!end.isEmpty() && e == null)) {
        continue;
      }
      if (e != null && e.isBefore(s)) {
        issues.add(issue(r.number(), "END_BEFORE_START", "end_date is before start_date"));
        continue;
      }
      byKey
          .computeIfAbsent(employee, k -> new ArrayList<>())
          .add(new HrRecord(r.number(), employee, status, s, e, source));
    }
    List<HrRecord> accepted = new ArrayList<>();
    for (var entry : byKey.entrySet()) {
      accepted.addAll(resolveDuplicates("employee " + entry.getKey(), entry.getValue(), issues));
    }
    accepted.sort(java.util.Comparator.comparingInt(HrRecord::row));
    return new Parsed<>(t.rows.size(), accepted, issues);
  }

  public static Parsed<IdentityRecord> identity(String csv) {
    Table t = table(csv, ID_COLUMNS, ID_REQUIRED);
    List<Issue> issues = new ArrayList<>();
    Map<String, List<IdentityRecord>> byKey = new LinkedHashMap<>();
    for (Csv.Row r : t.rows) {
      String provider = value(t, r, "provider");
      String account = value(t, r, "account_id");
      String ref = value(t, r, "employee_ref");
      String status = value(t, r, "account_status").toUpperCase(Locale.ROOT);
      String priv = value(t, r, "privileged").toLowerCase(Locale.ROOT);
      String role = value(t, r, "role");
      String source = value(t, r, "source_record_id");
      String bad =
          missing(
              r.number(),
              issues,
              "provider",
              provider,
              "account_id",
              account,
              "account_status",
              status,
              "privileged",
              priv,
              "source_record_id",
              source);
      if (bad != null
          || tooLong(r.number(), issues, provider, account, ref, status, role, source)) {
        continue;
      }
      if (!status.equals("ENABLED") && !status.equals("DISABLED")) {
        issues.add(
            issue(r.number(), "INVALID_VALUE", "account_status must be ENABLED or DISABLED"));
        continue;
      }
      if (!priv.equals("true") && !priv.equals("false")) {
        issues.add(issue(r.number(), "INVALID_VALUE", "privileged must be true or false"));
        continue;
      }
      byKey
          .computeIfAbsent(provider + "|" + account, k -> new ArrayList<>())
          .add(
              new IdentityRecord(
                  r.number(),
                  provider,
                  account,
                  ref.isEmpty() ? null : ref,
                  status.equals("ENABLED"),
                  priv.equals("true"),
                  role.isEmpty() ? null : role,
                  source));
    }
    List<IdentityRecord> accepted = new ArrayList<>();
    for (var entry : byKey.entrySet()) {
      accepted.addAll(
          resolveDuplicates(
              "account " + entry.getKey().replace('|', '/'), entry.getValue(), issues));
    }
    accepted.sort(java.util.Comparator.comparingInt(IdentityRecord::row));
    return new Parsed<>(t.rows.size(), accepted, issues);
  }

  /** Reviewer decisions of one or more campaigns; a second decision for an account conflicts. */
  public static Parsed<DecisionRecord> decisions(String csv) {
    Table t = table(csv, DEC_COLUMNS, DEC_COLUMNS);
    List<Issue> issues = new ArrayList<>();
    Map<String, List<DecisionRecord>> byKey = new LinkedHashMap<>();
    for (Csv.Row r : t.rows) {
      String campaign = value(t, r, "campaign_ref");
      String provider = value(t, r, "provider");
      String account = value(t, r, "account_id");
      String reviewer = value(t, r, "reviewer_ref");
      String decision = value(t, r, "decision").toUpperCase(Locale.ROOT);
      String at = value(t, r, "decided_at");
      String source = value(t, r, "source_record_id");
      String bad =
          missing(
              r.number(),
              issues,
              "campaign_ref",
              campaign,
              "provider",
              provider,
              "account_id",
              account,
              "reviewer_ref",
              reviewer,
              "decision",
              decision,
              "decided_at",
              at,
              "source_record_id",
              source);
      if (bad != null
          || tooLong(r.number(), issues, campaign, provider, account, reviewer, source)) {
        continue;
      }
      if (!DECISIONS.contains(decision)) {
        issues.add(
            issue(r.number(), "INVALID_VALUE", "decision must be CERTIFY, REVOKE or MODIFY"));
        continue;
      }
      java.time.Instant decidedAt;
      try {
        decidedAt = java.time.Instant.parse(at);
      } catch (DateTimeParseException e) {
        issues.add(
            issue(r.number(), "INVALID_DATE", "decided_at must be an ISO-8601 instant (UTC)"));
        continue;
      }
      byKey
          .computeIfAbsent(campaign + "|" + provider + "|" + account, k -> new ArrayList<>())
          .add(
              new DecisionRecord(
                  r.number(), campaign, provider, account, reviewer, decision, decidedAt, source));
    }
    List<DecisionRecord> accepted = new ArrayList<>();
    for (var entry : byKey.entrySet()) {
      accepted.addAll(
          resolveDuplicates(
              "decision " + entry.getKey().replace('|', '/'), entry.getValue(), issues));
    }
    accepted.sort(java.util.Comparator.comparingInt(DecisionRecord::row));
    return new Parsed<>(t.rows.size(), accepted, issues);
  }

  // ----------------------------------------------------------------------------------------------

  private record Table(List<String> header, List<Csv.Row> rows) {}

  private static Table table(String csv, List<String> known, List<String> required) {
    List<Csv.Row> all;
    try {
      all = Csv.parse(csv);
    } catch (Csv.CsvException e) {
      throw new AssuranceInputException("CSV_MALFORMED", e.getMessage());
    }
    if (all.isEmpty()) {
      throw new AssuranceInputException("CSV_EMPTY", "The file has no header row");
    }
    List<String> header = new ArrayList<>();
    for (String h : all.get(0).fields()) {
      header.add(h.trim().toLowerCase(Locale.ROOT));
    }
    for (String col : required) {
      if (!header.contains(col)) {
        throw new AssuranceInputException("CSV_MISSING_COLUMN", "Required column missing: " + col);
      }
    }
    for (String h : header) {
      if (!known.contains(h)) {
        throw new AssuranceInputException("CSV_UNKNOWN_COLUMN", "Unknown column: " + h);
      }
    }
    if (header.stream().distinct().count() != header.size()) {
      throw new AssuranceInputException("CSV_DUPLICATE_COLUMN", "A column appears twice");
    }
    List<Csv.Row> rows = all.subList(1, all.size());
    if (rows.size() > MAX_ROWS) {
      throw new AssuranceInputException("CSV_TOO_MANY_ROWS", "At most " + MAX_ROWS + " rows");
    }
    return new Table(header, rows);
  }

  private static String value(Table t, Csv.Row r, String column) {
    int i = t.header.indexOf(column);
    if (i < 0 || i >= r.fields().size()) {
      return "";
    }
    return r.fields().get(i).trim();
  }

  private static String missing(int row, List<Issue> issues, String... nameValuePairs) {
    for (int i = 0; i < nameValuePairs.length; i += 2) {
      if (nameValuePairs[i + 1].isEmpty()) {
        issues.add(issue(row, "MISSING_REQUIRED", nameValuePairs[i] + " is required"));
        return nameValuePairs[i];
      }
    }
    return null;
  }

  private static boolean tooLong(int row, List<Issue> issues, String... values) {
    for (String v : values) {
      if (v.length() > MAX_FIELD) {
        issues.add(issue(row, "VALUE_TOO_LONG", "a field exceeds " + MAX_FIELD + " characters"));
        return true;
      }
    }
    return false;
  }

  private static LocalDate date(int row, List<Issue> issues, String column, String value) {
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      issues.add(issue(row, "INVALID_DATE", column + " must be yyyy-MM-dd"));
      return null;
    }
  }

  /**
   * Identical duplicates collapse (warning); conflicting duplicates are all rejected (blocking).
   */
  private static <T> List<T> resolveDuplicates(String label, List<T> rows, List<Issue> issues) {
    if (rows.size() == 1) {
      return rows;
    }
    List<Integer> numbers = new ArrayList<>();
    for (T r : rows) {
      numbers.add(rowOf(r));
    }
    boolean identical = rows.stream().map(PopulationParser::withoutRow).distinct().count() == 1;
    if (identical) {
      for (int i = 1; i < numbers.size(); i++) {
        issues.add(
            issue(
                numbers.get(i),
                "DUPLICATE_IDENTICAL",
                label
                    + " repeats row "
                    + numbers.get(0)
                    + " with identical content; counted once"));
      }
      return List.of(rows.get(0));
    }
    for (int n : numbers) {
      issues.add(
          issue(
              n,
              "CONFLICTING_RECORDS",
              label + " appears in rows " + numbers + " with different content; none is accepted"));
    }
    return List.of();
  }

  private static int rowOf(Object r) {
    if (r instanceof DecisionRecord d) {
      return d.row();
    }
    return r instanceof HrRecord h ? h.row() : ((IdentityRecord) r).row();
  }

  private static Object withoutRow(Object r) {
    if (r instanceof HrRecord h) {
      return List.of(
          h.employeeId(),
          h.status(),
          h.startDate(),
          String.valueOf(h.endDate()),
          h.sourceRecordId());
    }
    if (r instanceof DecisionRecord d) {
      return List.of(
          d.campaignRef(),
          d.provider(),
          d.accountId(),
          d.reviewerRef(),
          d.decision(),
          d.decidedAt(),
          d.sourceRecordId());
    }
    IdentityRecord i = (IdentityRecord) r;
    return List.of(
        i.provider(),
        i.accountId(),
        String.valueOf(i.employeeRef()),
        i.enabled(),
        i.privileged(),
        String.valueOf(i.role()),
        i.sourceRecordId());
  }

  /** Conflicts and rejected rows can hide records; identical duplicates cannot. */
  private static Issue issue(Integer row, String code, String detail) {
    boolean blocking = !code.equals("DUPLICATE_IDENTICAL");
    return new Issue(row, code, detail, blocking);
  }
}
