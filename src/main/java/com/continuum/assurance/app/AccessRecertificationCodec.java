package com.continuum.assurance.app;

import static com.continuum.assurance.app.AssessmentParser.bad;
import static com.continuum.assurance.app.AssessmentParser.nonNegativeInt;
import static com.continuum.assurance.app.AssessmentParser.require;
import static com.continuum.assurance.app.AssessmentParser.text;

import com.continuum.assurance.domain.UserAccessRecertification;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The user access recertification part of an assessment: the campaign (reference, system, start and
 * due dates) and the number of accounts the producer says were in scope.
 */
@Component
class AccessRecertificationCodec implements AssessmentCodec {

  private static final Set<String> CAMPAIGN_FIELDS =
      Set.of("ref", "system", "startDate", "dueDate");

  @Override
  public String family() {
    return UserAccessRecertification.KEY;
  }

  @Override
  public Set<String> fields() {
    return Set.of("campaign", "declaredAccountCount");
  }

  @Override
  public Section parse(JsonNode root) {
    int declared = nonNegativeInt(require(root, "declaredAccountCount"), "declaredAccountCount");
    JsonNode c = require(root, "campaign");
    if (!c.isObject()) {
      throw bad("ASSESSMENT_FIELD_INVALID", "campaign must be an object");
    }
    for (String name : c.propertyNames()) {
      if (!CAMPAIGN_FIELDS.contains(name)) {
        throw bad("ASSESSMENT_UNKNOWN_FIELD", "Unknown field: campaign." + name);
      }
    }
    Map<String, Object> campaign = new LinkedHashMap<>();
    campaign.put("ref", text(c, "ref", 1, 200));
    campaign.put("system", text(c, "system", 1, 200));
    LocalDate start = date(c, "startDate");
    LocalDate due = date(c, "dueDate");
    if (due.isBefore(start)) {
      throw bad("ASSESSMENT_FIELD_INVALID", "campaign.dueDate must not be before startDate");
    }
    campaign.put("startDate", start.toString());
    campaign.put("dueDate", due.toString());
    return new Section(declared, List.of(), campaign);
  }

  private static LocalDate date(JsonNode c, String field) {
    try {
      return LocalDate.parse(text(c, field, 10, 10));
    } catch (DateTimeParseException e) {
      throw bad("ASSESSMENT_FIELD_INVALID", "campaign." + field + " must be yyyy-MM-dd");
    }
  }

  @Override
  public void writeCanonical(Map<String, Object> m, AssessmentParser.Parsed p) {
    m.put("declaredAccountCount", p.declaredCount());
    m.put("campaign", new java.util.TreeMap<>(p.campaign()));
  }
}
