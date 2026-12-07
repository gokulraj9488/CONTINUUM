package com.continuum.assurance.app;

import static com.continuum.assurance.app.AssessmentParser.bad;
import static com.continuum.assurance.app.AssessmentParser.nonNegativeInt;
import static com.continuum.assurance.app.AssessmentParser.require;
import static com.continuum.assurance.app.AssessmentParser.text;

import com.continuum.assurance.domain.AssuranceModel.AssessedAccount;
import com.continuum.assurance.domain.PrivilegedAccessReview;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The privileged access review part of an assessment: the declared count of privileged accounts and
 * the list of accounts the producer says it reviewed. Moved unchanged from the shared parser.
 */
@Component
class PrivilegedAccessCodec implements AssessmentCodec {

  @Override
  public String family() {
    return PrivilegedAccessReview.KEY;
  }

  @Override
  public Set<String> fields() {
    return Set.of("declaredPrivilegedAccountCount", "reviewedAccounts");
  }

  @Override
  public Section parse(JsonNode root) {
    int declared =
        nonNegativeInt(
            require(root, "declaredPrivilegedAccountCount"), "declaredPrivilegedAccountCount");
    return new Section(declared, accounts(require(root, "reviewedAccounts")));
  }

  @Override
  public void writeCanonical(Map<String, Object> m, AssessmentParser.Parsed p) {
    m.put("declaredPrivilegedAccountCount", p.declaredCount());
    List<Object> accounts = new ArrayList<>();
    for (AssessedAccount a : p.accounts()) {
      Map<String, Object> x = new java.util.TreeMap<>();
      x.put("provider", a.provider());
      x.put("accountId", a.accountId());
      if (a.reviewOutcome() != null) {
        x.put("outcome", a.reviewOutcome());
      }
      accounts.add(x);
    }
    m.put("reviewedAccounts", accounts);
  }

  private static List<AssessedAccount> accounts(JsonNode n) {
    if (!n.isArray() || n.size() > AssessmentParser.MAX_ACCOUNTS) {
      throw bad(
          "ASSESSMENT_FIELD_INVALID",
          "reviewedAccounts must be an array of at most " + AssessmentParser.MAX_ACCOUNTS);
    }
    List<AssessedAccount> out = new ArrayList<>();
    Set<String> keys = new HashSet<>();
    for (JsonNode a : n) {
      if (!a.isObject()) {
        throw bad("ASSESSMENT_FIELD_INVALID", "Each reviewed account must be an object");
      }
      for (String name : a.propertyNames()) {
        if (!Set.of("provider", "accountId", "outcome").contains(name)) {
          throw bad("ASSESSMENT_UNKNOWN_FIELD", "Unknown field: reviewedAccounts[]." + name);
        }
      }
      String provider = text(a, "provider", 1, 200);
      String account = text(a, "accountId", 1, 200);
      String outcome = null;
      if (a.has("outcome") && !a.get("outcome").isNull()) {
        outcome = text(a, "outcome", 1, 100);
      }
      AssessedAccount acc = new AssessedAccount(provider, account, outcome);
      if (!keys.add(acc.key())) {
        throw bad("ASSESSMENT_DUPLICATE", "Account listed twice: " + provider + "/" + account);
      }
      out.add(acc);
    }
    out.sort(Comparator.comparing(AssessedAccount::key));
    return out;
  }
}
