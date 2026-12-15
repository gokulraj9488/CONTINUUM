package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.app.SourceSystemService;
import com.continuum.platform.actor.ActorMembershipService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditQueryService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * FR-A-03: configuration changes are audited. Connector (source) registration and its state
 * changes, and a person's role assignment, each leave one audit record of the acting person with
 * the identifiers changed, and the hash chain stays valid. Rule, policy and AI policy changes are
 * covered by their own tests (RuleLifecycleIT, TenantPolicyAdministrationIT, AiPolicyIT).
 */
class ConfigurationAuditIT extends IntegrationFlowTest {

  @Autowired SourceSystemService sourceSystems;
  @Autowired ActorMembershipService members;
  @Autowired AuditQueryService audit;

  @Test
  void connectorRegistrationSourceStateAndRoleAssignmentAreEachAudited() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);

    Src hris = registerSource(t, "hris", "HRIS");
    sourceSystems.setState(admin, hris.sourceId(), "SUSPENDED", "maintenance window");
    CommandContext person = analyst(t, "role-change-1");
    members.setRoles(
        admin, person.actor().id(), Set.of("analyst", "auditor_readonly"), "covers audits");

    List<AuditRecordView> records = records(admin);
    AuditRecordView registered = single(records, "integration.source.register");
    assertThat(registered.actorId()).isEqualTo(admin.actor().id());
    assertThat(registered.details()).contains(hris.sourceId().toString());

    AuditRecordView state = single(records, "integration.source.state");
    assertThat(state.actorId()).isEqualTo(admin.actor().id());
    assertThat(state.details()).contains(hris.sourceId().toString()).contains("SUSPENDED");

    AuditRecordView role = single(records, "organisation.member.role.change");
    assertThat(role.actorId()).isEqualTo(admin.actor().id());
    assertThat(role.details())
        .contains(person.actor().id().toString())
        .contains("auditor_readonly");

    assertThat(audit.verify(admin).valid()).isTrue();
  }

  private static AuditRecordView single(List<AuditRecordView> records, String commandType) {
    List<AuditRecordView> found =
        records.stream()
            .filter(r -> r.commandType().equals(commandType))
            .filter(r -> r.outcome().name().equals("SUCCESS"))
            .toList();
    assertThat(found).as(commandType).hasSize(1);
    return found.get(0);
  }

  private List<AuditRecordView> records(CommandContext admin) {
    List<AuditRecordView> out = new ArrayList<>();
    long after = 0;
    while (true) {
      List<AuditRecordView> page = audit.list(admin, after, 500);
      if (page.isEmpty()) {
        return out;
      }
      out.addAll(page);
      after = page.get(page.size() - 1).sequence();
    }
  }
}
