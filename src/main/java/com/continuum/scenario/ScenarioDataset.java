package com.continuum.scenario;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * The synthetic organisation of one scenario run. Every value is fictional: names are invented,
 * e-mail addresses use the reserved {@code northwind.example} domain (RFC 2606), and every
 * identifier carries the run number, so two runs never share a person, an account or a source. The
 * dataset is stored with the run together with its SHA-256, so a run can always say exactly what it
 * was given.
 */
public final class ScenarioDataset {

  /** Fictional leavers, one per run in turn. The showcase (run 1) uses the first. */
  private static final List<String[]> LEAVERS =
      List.of(
          new String[] {"Dana Whitfield", "dwhitfield"},
          new String[] {"Jordan Lee", "jlee"},
          new String[] {"Sasha Novak", "snovak"},
          new String[] {"Robin Chen", "rchen"},
          new String[] {"Kim Alvarez", "kalvarez"});

  public static final String DOMAIN = "northwind.example";

  private ScenarioDataset() {}

  /** The dataset of run {@code runNo}. Deterministic: the same run number gives the same data. */
  public static Map<String, Object> of(int runNo) {
    String[] leaver = LEAVERS.get((runNo - 1) % LEAVERS.size());
    String suffix = "r" + runNo;
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("organisation", "Northwind (synthetic)");
    d.put("syntheticNotice", "Every person, account and record in this dataset is fictional.");
    d.put("runNo", runNo);
    d.put("hrisSourceKey", "nw-hris-" + suffix);
    d.put("idpSourceKey", "nw-idp-" + suffix);
    d.put(
        "employee",
        map(
            "employeeId",
            "NW-" + runNo + "-1001",
            "displayName",
            runNo == 1 ? leaver[0] : leaver[0] + " (run " + runNo + ")",
            "email",
            leaver[1] + "." + suffix + "@" + DOMAIN,
            "title",
            "Treasury analyst"));
    d.put(
        "manager",
        map(
            "employeeId",
            "NW-" + runNo + "-1000",
            "displayName",
            runNo == 1 ? "Morgan Ellis" : "Morgan Ellis (run " + runNo + ")",
            "email",
            "mellis." + suffix + "@" + DOMAIN,
            "title",
            "Head of Treasury"));
    d.put(
        "identityAccount",
        map(
            "accountRef",
            "acct-" + leaver[1] + "-" + suffix,
            "login",
            leaver[1] + "-" + suffix,
            "privileged",
            true,
            "enabled",
            true));
    d.put(
        "asset",
        map(
            "assetRef", "asset-payroll-" + suffix,
            "name", "Payroll and treasury system",
            "criticality", "HIGH",
            "dataClassification", "CONFIDENTIAL"));
    d.put("organisationalUnit", map("name", "Group Finance", "unitType", "DEPARTMENT"));
    d.put("policy", map("title", "Access management policy", "version", "4.2"));
    d.put("obligation", map("identifier", "SOX-ITGC-AC-04", "sourceType", "REGULATION"));
    d.put(
        "control",
        map(
            "identifier",
            "AC-07 Leaver access removal",
            "controlType",
            "PREVENTIVE",
            "frequency",
            "EVENT_DRIVEN"));
    d.put("risk", map("title", "Unauthorised payments through retained access", "rating", "HIGH"));
    d.put(
        "timeline",
        map(
            "managerHired", "P900D before the run",
            "employeeHired", "P120D before the run",
            "terminated", "PT2H before the run"));
    d.put("rule", "R-ACCESS-001");
    return d;
  }

  /** SHA-256 of the dataset's JSON (keys in their fixed insertion order). */
  public static String hash(JsonMapper json, Map<String, Object> dataset) {
    try {
      byte[] bytes = json.writeValueAsString(dataset).getBytes(StandardCharsets.UTF_8);
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> section(Map<String, Object> dataset, String key) {
    return (Map<String, Object>) dataset.get(key);
  }

  private static Map<String, Object> map(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }
}
