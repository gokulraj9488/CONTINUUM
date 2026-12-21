package com.continuum.platform.identity;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.identity.internal.IdentityRepository.OrganisationRow;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Every safeguard of archiving an organisation, on its own and with no database. The accidental
 * test organisation may be archived; the showcase organisation and an existing organisation may
 * not, by any request.
 */
class OrganisationArchiveGuardTest {

  private static final List<String> ARCHIVABLE = List.of("accidental-test");
  private static final UUID ADMIN = UUID.randomUUID();
  private static final UUID OTHER = UUID.randomUUID();

  private static OrganisationRow org(String slug, Instant archivedAt) {
    return new OrganisationRow(
        UUID.randomUUID(),
        slug,
        "Name of " + slug,
        "{}",
        Instant.parse("2026-12-01T00:00:00Z"),
        archivedAt);
  }

  // ----------------------------------------------------------------------------- the request

  @Test
  void aPlatformAdministratorMayArchiveADesignatedOrganisationWithAMatchingConfirmation() {
    assertThatCode(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    true, ARCHIVABLE, "accidental-test", "accidental-test"))
        .doesNotThrowAnyException();
  }

  @Test
  void aCallerWhoIsNotAPlatformAdministratorIsRefusedEvenForADesignatedOrganisation() {
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    false, ARCHIVABLE, "accidental-test", "accidental-test"))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void theShowcaseAndExistingOrganisationsAreRefusedBecauseTheOperatorDidNotNameThem() {
    for (String slug : List.of("northwind-demo", "northwind-holdings", "anything-else")) {
      assertThatThrownBy(() -> OrganisationArchiveGuard.checkRequest(true, ARCHIVABLE, slug, slug))
          .as(slug)
          .isInstanceOf(AuthorisationDeniedException.class);
    }
  }

  @Test
  void nothingCanBeArchivedWhileTheListOfDesignatedOrganisationsIsEmpty() {
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    true, List.of(), "accidental-test", "accidental-test"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    true, null, "accidental-test", "accidental-test"))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void aBlankIdentifierIsNeverDesignated() {
    for (String blank : new String[] {null, "", "   "}) {
      assertThatThrownBy(
              () -> OrganisationArchiveGuard.checkRequest(true, ARCHIVABLE, blank, blank))
          .isInstanceOf(AuthorisationDeniedException.class);
    }
  }

  @Test
  void theIdentifierIsComparedTrimmedAndLowerCaseButNeverByPrefix() {
    assertThatCode(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    true, ARCHIVABLE, "  Accidental-Test ", "ACCIDENTAL-TEST"))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    true, ARCHIVABLE, "accidental-test-2", "accidental-test-2"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRequest(true, ARCHIVABLE, "accidental", "accidental"))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void theConfirmationMustRepeatTheIdentifier() {
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRequest(
                    true, ARCHIVABLE, "accidental-test", "northwind-demo"))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("confirm");
  }

  // --------------------------------------------------------------------------- the organisation

  @Test
  void anOrganisationWhoseOnlyMemberIsTheCallerIsAcceptedWithAReason() {
    assertThatCode(
            () ->
                OrganisationArchiveGuard.checkOrganisation(
                    org("accidental-test", null),
                    "accidental-test",
                    "created by mistake",
                    ADMIN,
                    List.of(ADMIN)))
        .doesNotThrowAnyException();
    // An organisation with no member at all is just as acceptable.
    assertThatCode(
            () ->
                OrganisationArchiveGuard.checkOrganisation(
                    org("accidental-test", null), "accidental-test", "why", ADMIN, List.of()))
        .doesNotThrowAnyException();
  }

  @Test
  void theTenantIdentifierAndTheSlugMustNameTheSameOrganisation() {
    // The request names the designated slug, but the tenant identifier belongs to another one.
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkOrganisation(
                    org("northwind-holdings", null),
                    "accidental-test",
                    "why",
                    ADMIN,
                    List.of(ADMIN)))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("do not name the same organisation");
  }

  @Test
  void aReasonIsRequired() {
    for (String reason : new String[] {null, "", "   "}) {
      assertThatThrownBy(
              () ->
                  OrganisationArchiveGuard.checkOrganisation(
                      org("accidental-test", null),
                      "accidental-test",
                      reason,
                      ADMIN,
                      List.of(ADMIN)))
          .isInstanceOf(ValidationException.class);
    }
  }

  @Test
  void anOrganisationWithAnotherMemberIsRefused() {
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkOrganisation(
                    org("accidental-test", null),
                    "accidental-test",
                    "why",
                    ADMIN,
                    List.of(ADMIN, OTHER)))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("sole member");
    // Someone else alone is refused as well: the caller is not the organisation's only member.
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkOrganisation(
                    org("accidental-test", null), "accidental-test", "why", ADMIN, List.of(OTHER)))
        .isInstanceOf(ConflictException.class);
  }

  @Test
  void anAlreadyArchivedOrganisationIsRefused() {
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkOrganisation(
                    org("accidental-test", Instant.parse("2026-12-20T00:00:00Z")),
                    "accidental-test",
                    "why",
                    ADMIN,
                    List.of(ADMIN)))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("already archived");
  }

  // ------------------------------------------------------------------------------- restoring

  @Test
  void anArchivedDesignatedOrganisationMayBeRestoredByAPlatformAdministrator() {
    assertThatCode(
            () ->
                OrganisationArchiveGuard.checkRestore(
                    true,
                    ARCHIVABLE,
                    org("accidental-test", Instant.parse("2026-12-20T00:00:00Z")),
                    "accidental-test"))
        .doesNotThrowAnyException();
  }

  @Test
  void restoringFollowsTheSameRules() {
    OrganisationRow archived = org("accidental-test", Instant.parse("2026-12-20T00:00:00Z"));
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRestore(
                    false, ARCHIVABLE, archived, "accidental-test"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRestore(
                    true, ARCHIVABLE, org("northwind-demo", Instant.now()), "northwind-demo"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRestore(
                    true, ARCHIVABLE, org("northwind-holdings", Instant.now()), "accidental-test"))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                OrganisationArchiveGuard.checkRestore(
                    true, ARCHIVABLE, org("accidental-test", null), "accidental-test"))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("not archived");
  }
}
