package com.continuum.demo;

import com.continuum.assurance.app.AssessmentService;
import com.continuum.assurance.app.AssuranceEvidenceService;
import com.continuum.assurance.app.PopulationService;
import com.continuum.assurance.app.RunService;
import com.continuum.demo.DemoScenario.Account;
import com.continuum.platform.actor.CommandContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The AP-2 part of the demonstration: an AI-generated privileged access review that claims every
 * account passed, tested by CONTINUUM against the same fictional HR and identity data the rest of
 * the scenario uses. Built through the real assurance services, exactly as a person would through
 * the console: evidence stored and hashed, populations imported, the assessment submitted, the run
 * executed. The run is left unreviewed so that a visitor records the human decision and replays it.
 *
 * <p>Everything here is synthetic and labelled as such; the "AI" that produced the assessment is a
 * fictional tool, not a model call.
 */
@Component
public class DemoAssurance {

  public static final String SOURCE_REF = "PAR-2026-Q4";
  public static final String EVIDENCE_REF = "par-2026-q4-ai-signoff";
  public static final String PROVIDER = "idp";

  private final AssuranceEvidenceService evidence;
  private final PopulationService populations;
  private final AssessmentService assessments;
  private final RunService runs;

  public DemoAssurance(
      AssuranceEvidenceService evidence,
      PopulationService populations,
      AssessmentService assessments,
      RunService runs) {
    this.evidence = evidence;
    this.populations = populations;
    this.assessments = assessments;
    this.runs = runs;
  }

  /** Seeds the assurance scenario as the analyst; returns the id of the completed run. */
  public UUID seed(
      CommandContext analyst,
      List<Account> accounts,
      List<String> disabledRefs,
      Instant hired,
      Instant left,
      Instant now) {
    String signoff =
        "SYNTHETIC DEMONSTRATION DATA. Privileged access review "
            + SOURCE_REF
            + " for Northwind Assurance (fictional).\n"
            + "Produced by: GRC Copilot (a fictional AI assessment tool).\n"
            + "Conclusion: PASSED. All privileged accounts were reviewed and retained; no leaver"
            + " holds privileged access.\n";
    evidence.ingest(
        analyst,
        new AssuranceEvidenceService.IngestCommand(
            EVIDENCE_REF,
            "ASSESSMENT_EVIDENCE",
            "synthetic-grc",
            "text/plain",
            "MEDIUM",
            null,
            signoff.getBytes(StandardCharsets.UTF_8)));

    StringBuilder hr =
        new StringBuilder("employee_id,employment_status,start_date,end_date,source_record_id\n");
    StringBuilder idp =
        new StringBuilder(
            "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n");
    for (Account a : accounts) {
      boolean stillEmployed = a.person().startsWith("Robin");
      hr.append(a.employeeId())
          .append(',')
          .append(stillEmployed ? "ACTIVE" : "TERMINATED")
          .append(',')
          .append(date(hired))
          .append(',')
          .append(stillEmployed ? "" : date(left))
          .append(",HR-")
          .append(a.employeeId())
          .append('\n');
      idp.append(PROVIDER)
          .append(',')
          .append(a.login())
          .append(',')
          .append(a.employeeId())
          .append(',')
          .append(disabledRefs.contains(a.ref()) ? "DISABLED" : "ENABLED")
          .append(',')
          .append(a.privileged())
          .append(',')
          .append(a.privileged() ? "Administrator" : "User")
          .append(',')
          .append(a.ref())
          .append('\n');
    }
    UUID hrSnapshot =
        snapshot(analyst, "HR", "hris-export-" + SOURCE_REF, "synthetic-hris", hr, now);
    UUID idSnapshot =
        snapshot(analyst, "IDENTITY", "idp-export-" + SOURCE_REF, "synthetic-idp", idp, now);

    int privileged = (int) accounts.stream().filter(Account::privileged).count();
    StringBuilder reviewed = new StringBuilder();
    for (Account a : accounts) {
      if (a.privileged()) {
        if (reviewed.length() > 0) {
          reviewed.append(',');
        }
        reviewed
            .append("{\"provider\":\"")
            .append(PROVIDER)
            .append("\",\"accountId\":\"")
            .append(a.login())
            .append("\",\"outcome\":\"RETAINED\"}");
      }
    }
    String assessment =
        "{\"schemaVersion\":\"1\",\"controlFamily\":\"PRIVILEGED_ACCESS_REVIEW\","
            + "\"sourceSystem\":\"synthetic-grc\",\"sourceRef\":\""
            + SOURCE_REF
            + "\",\"controlRef\":\"AC-12\",\"asOf\":\""
            + now.minusSeconds(3600)
            + "\",\"conclusion\":\"PASSED\","
            + "\"producedBy\":{\"kind\":\"AI\",\"name\":\"GRC Copilot (fictional AI tool)\"},"
            + "\"declaredPrivilegedAccountCount\":"
            + privileged
            + ",\"claims\":["
            + "{\"key\":\"c1\",\"type\":\"NO_TERMINATED_HOLDERS\",\"statement\":\"No leaver holds"
            + " privileged access\"},"
            + "{\"key\":\"c2\",\"type\":\"POPULATION_COMPLETE\",\"statement\":\"All privileged"
            + " accounts were reviewed\"},"
            + "{\"key\":\"c3\",\"type\":\"POPULATION_COUNT\",\"statement\":\""
            + privileged
            + " privileged account(s) in scope\",\"value\":"
            + privileged
            + "},"
            + "{\"key\":\"c4\",\"type\":\"ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES\",\"statement\":\"Each"
            + " reviewed account maps to an employee\"}],"
            + "\"reviewedAccounts\":["
            + reviewed
            + "],\"evidenceRefs\":[\""
            + EVIDENCE_REF
            + "\"]}";
    AssessmentService.Submission submission = assessments.submit(analyst, assessment);
    return runs.start(analyst, submission.versionId(), hrSnapshot, idSnapshot).run().runId();
  }

  private UUID snapshot(
      CommandContext ctx, String kind, String ref, String source, StringBuilder csv, Instant asOf) {
    return populations
        .importSnapshot(
            ctx,
            new PopulationService.ImportCommand(
                kind, ref, source, asOf, null, csv.toString().getBytes(StandardCharsets.UTF_8)))
        .snapshotId();
  }

  private static String date(Instant i) {
    return LocalDate.ofInstant(i, ZoneOffset.UTC).toString();
  }
}
