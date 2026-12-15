package com.continuum.demo;

import com.continuum.assurance.app.AssessmentService;
import com.continuum.assurance.app.AssuranceEvidenceService;
import com.continuum.assurance.app.AssuranceInvestigationService;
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
  public static final String UAR_SOURCE_REF = "UAR-2026-Q4";
  public static final String UAR_EVIDENCE_REF = "uar-2026-q4-ai-signoff";

  /**
   * What the seeding produced: the two completed runs and the investigation opened from a finding.
   */
  public record Seeded(UUID privilegedRunId, UUID recertificationRunId, UUID investigationId) {}

  private final AssuranceEvidenceService evidence;
  private final PopulationService populations;
  private final AssessmentService assessments;
  private final RunService runs;
  private final AssuranceInvestigationService investigations;

  public DemoAssurance(
      AssuranceEvidenceService evidence,
      PopulationService populations,
      AssessmentService assessments,
      RunService runs,
      AssuranceInvestigationService investigations) {
    this.investigations = investigations;
    this.evidence = evidence;
    this.populations = populations;
    this.assessments = assessments;
    this.runs = runs;
  }

  /** Seeds the assurance scenario as the analyst; both runs are left unreviewed. */
  public Seeded seed(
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

    StringBuilder hr = hrCsv(accounts, hired, left, false, now);
    StringBuilder idp = idpCsv(accounts, disabledRefs);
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
    UUID parRun = runs.start(analyst, submission.versionId(), hrSnapshot, idSnapshot).run().runId();

    // User access recertification: a second AI-written claim, tested the same way, against the
    // same HR and identity data plus the reviewer decisions of the access review campaign.
    UUID decisionSnapshot =
        snapshot(
            analyst,
            "REVIEW_DECISION",
            "reviewer-decisions-" + UAR_SOURCE_REF,
            "synthetic-grc",
            decisions(now),
            now);
    evidence.ingest(
        analyst,
        new AssuranceEvidenceService.IngestCommand(
            UAR_EVIDENCE_REF,
            "ASSESSMENT_EVIDENCE",
            "synthetic-grc",
            "text/plain",
            "MEDIUM",
            null,
            ("SYNTHETIC DEMONSTRATION DATA. Quarterly user access recertification "
                    + UAR_SOURCE_REF
                    + " for Northwind Assurance (fictional).\n"
                    + "Produced by: GRC Copilot (a fictional AI assessment tool).\n"
                    + "Conclusion: PASSED. Every account was reviewed, no leaver was certified,"
                    + " all revocations were carried out and reviewers were independent.\n")
                .getBytes(StandardCharsets.UTF_8)));
    String uar =
        "{\"schemaVersion\":\"1\",\"controlFamily\":\"USER_ACCESS_RECERTIFICATION\","
            + "\"sourceSystem\":\"synthetic-grc\",\"sourceRef\":\""
            + UAR_SOURCE_REF
            + "\",\"controlRef\":\"AC-2\",\"asOf\":\""
            + now.minusSeconds(1800)
            + "\",\"conclusion\":\"PASSED\","
            + "\"producedBy\":{\"kind\":\"AI\",\"name\":\"GRC Copilot (fictional AI tool)\"},"
            + "\"declaredAccountCount\":"
            + accounts.size()
            + ",\"campaign\":{\"ref\":\"Q4-UAR\",\"system\":\""
            + PROVIDER
            + "\",\"startDate\":\""
            + date(now.minusSeconds(30L * 86400))
            + "\",\"dueDate\":\""
            + date(now.minusSeconds(10L * 86400))
            + "\"},\"claims\":["
            + "{\"key\":\"c1\",\"type\":\"ALL_ACCOUNTS_REVIEWED\",\"statement\":\"Every account"
            + " was reviewed\"},"
            + "{\"key\":\"c2\",\"type\":\"NO_LEAVER_CERTIFIED\",\"statement\":\"No leaver was"
            + " certified\"},"
            + "{\"key\":\"c3\",\"type\":\"REVOCATIONS_EXECUTED\",\"statement\":\"Every revocation was"
            + " carried out\"},"
            + "{\"key\":\"c4\",\"type\":\"REVIEWERS_INDEPENDENT\",\"statement\":\"No one reviewed their"
            + " own access\"},"
            + "{\"key\":\"c5\",\"type\":\"COMPLETED_ON_TIME\",\"statement\":\"The campaign finished on"
            + " time\"}],\"evidenceRefs\":[\""
            + UAR_EVIDENCE_REF
            + "\"]}";
    AssessmentService.Submission uarSubmission = assessments.submit(analyst, uar);
    UUID uarRun =
        runs.start(
                analyst,
                uarSubmission.versionId(),
                java.util.Map.of(
                    "HR", hrSnapshot, "IDENTITY", idSnapshot, "REVIEW_DECISION", decisionSnapshot))
            .run()
            .runId();

    // A person's first step on a finding: open a persistent investigation from it.
    UUID investigation =
        investigations
            .open(
                analyst,
                new AssuranceInvestigationService.OpenCommand(
                    parRun,
                    1,
                    "Leaver's privileged account found by independent testing",
                    null,
                    "The AI review claimed no leaver holds privileged access; the independent test"
                        + " found otherwise.",
                    null))
            .investigationId();
    return new Seeded(parRun, uarRun, investigation);
  }

  /**
   * A controlled organisational change for the demonstration: HR republishes its export, and Robin
   * Chen is now reported as having left. It is imported through the same service as any export, so
   * every earlier run becomes stale for a stated reason and nothing already recorded changes.
   */
  public UUID publishOrgChange(
      CommandContext analyst, List<Account> accounts, Instant now, long sequence) {
    Instant hired = now.minusSeconds(120L * 86400);
    Instant left = now.minusSeconds(3L * 86400);
    return snapshot(
        analyst,
        "HR",
        "hris-export-org-change-" + sequence,
        "synthetic-hris",
        hrCsv(accounts, hired, left, true, now),
        now);
  }

  /** The identity export: one row per account, with the accounts named in disabledRefs disabled. */
  private static StringBuilder idpCsv(List<Account> accounts, List<String> disabledRefs) {
    StringBuilder idp =
        new StringBuilder(
            "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n");
    for (Account a : accounts) {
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
    return idp;
  }

  /**
   * A revised identity export in which the leaver's privileged account has been disabled by the
   * administrator (Dana's and Kim's were already). It is imported through the same service as any
   * export under the SAME logical reference as the original, so it becomes a new, separate version
   * of that evidence: the original export, its hash and every earlier run stay exactly as they
   * were, and only a person-started reassessment uses the new version.
   */
  public UUID publishIdentityChange(CommandContext analyst, List<Account> accounts, Instant now) {
    List<String> disabled = new java.util.ArrayList<>(List.of("acct-dana", "acct-kim"));
    accounts.stream().filter(Account::privileged).forEach(a -> disabled.add(a.ref()));
    return snapshot(
        analyst,
        "IDENTITY",
        "idp-export-" + SOURCE_REF,
        "synthetic-idp",
        idpCsv(accounts, disabled),
        now);
  }

  private static StringBuilder hrCsv(
      List<Account> accounts, Instant hired, Instant left, boolean robinLeft, Instant now) {
    StringBuilder hr =
        new StringBuilder("employee_id,employment_status,start_date,end_date,source_record_id\n");
    for (Account a : accounts) {
      boolean robin = a.person().startsWith("Robin");
      boolean stillEmployed = robin && !robinLeft;
      hr.append(a.employeeId())
          .append(',')
          .append(stillEmployed ? "ACTIVE" : "TERMINATED")
          .append(',')
          .append(date(hired))
          .append(',')
          .append(stillEmployed ? "" : date(endDate(a, now, left)))
          .append(",HR-")
          .append(a.employeeId())
          .append('\n');
    }
    return hr;
  }

  /**
   * When each leaver left. Morgan Ellis left BEFORE the Q4 campaign's decisions were made (they are
   * dated 15 days ago), so certifying Morgan's access is a certified-leaver defect that AR-06 must
   * find. Alex Rivera left three days ago, after the decisions, so Alex's certification was
   * legitimate when it was made (AR-06 correctly does not fire for Alex; the privileged access
   * review finds Alex's still-enabled account instead).
   */
  static Instant endDate(Account a, Instant now, Instant left) {
    if (a.person().startsWith("Robin")) {
      return now.minusSeconds(86400);
    }
    if (a.person().startsWith("Morgan")) {
      return now.minusSeconds(20L * 86400);
    }
    return left;
  }

  /**
   * The reviewer decisions of the fictional Q4 campaign, with deliberate defects: a leaver (Morgan
   * Ellis) was certified, a revocation was never carried out, a reviewer reviewed their own access
   * and one account was never reviewed. Robin Chen (E2005) is the reviewer.
   */
  private static StringBuilder decisions(Instant now) {
    String at = now.minusSeconds(15L * 86400).toString();
    String head = "Q4-UAR," + PROVIDER + ",";
    StringBuilder d =
        new StringBuilder(
            "campaign_ref,provider,account_id,reviewer_ref,decision,decided_at,source_record_id\n");
    d.append(head).append("dwhitfield,E2005,REVOKE,").append(at).append(",D1\n");
    d.append(head).append("arivera,E2005,CERTIFY,").append(at).append(",D2\n");
    d.append(head).append("jlee,E2005,REVOKE,").append(at).append(",D3\n");
    d.append(head).append("kalvarez,E2005,REVOKE,").append(at).append(",D4\n");
    d.append(head).append("rchen,E2005,CERTIFY,").append(at).append(",D5\n");
    d.append(head).append("mellis,E2005,CERTIFY,").append(at).append(",D6\n");
    return d;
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
