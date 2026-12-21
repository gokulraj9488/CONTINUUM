package com.continuum.platform.identity;

import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.identity.internal.IdentityRepository.OrganisationRow;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The safeguards of archiving an organisation, as plain checks with no database, so that every one
 * of them is tested on its own. An organisation can be archived only when all of these hold:
 *
 * <ol>
 *   <li>the caller is a platform administrator;
 *   <li>the operator has named the organisation's identifier in {@code
 *       continuum.identity.archivable-organisations} (empty by default, so nothing can be archived
 *       until someone decides that it may);
 *   <li>the request names the organisation twice, by its tenant identifier and by its identifier
 *       (slug), and both belong to the same organisation, and the identifier is typed a second time
 *       to confirm;
 *   <li>a reason is given;
 *   <li>the organisation is not already archived;
 *   <li>nobody except the caller is a member.
 * </ol>
 *
 * The checks run in this order. The designation comes before anything is read, so a refusal never
 * reveals whether an organisation exists.
 */
final class OrganisationArchiveGuard {

  private OrganisationArchiveGuard() {}

  /** The identifier as it is compared everywhere: trimmed and lower-case. */
  static String normalise(String slug) {
    return slug == null ? "" : slug.trim().toLowerCase(Locale.ROOT);
  }

  /** Before the organisation is read: who may ask, and for which identifier. */
  static void checkRequest(
      boolean platformAdmin, List<String> archivable, String slug, String confirmSlug) {
    requirePlatformAdmin(platformAdmin);
    String s = normalise(slug);
    if (s.isEmpty() || archivable == null || !archivable.contains(s)) {
      throw new AuthorisationDeniedException(
          "platform.organisation.archive",
          "This organisation has not been designated for archiving by the operator");
    }
    if (!s.equals(normalise(confirmSlug))) {
      throw new ValidationException(
          "CONFIRMATION_MISMATCH", "Type the organisation's identifier to confirm");
    }
  }

  /** After the organisation is read by its tenant identifier. */
  static void checkOrganisation(
      OrganisationRow org,
      String slug,
      String reason,
      UUID caller,
      Collection<UUID> memberUserIds) {
    if (!org.slug().equals(normalise(slug))) {
      throw new ValidationException(
          "ORGANISATION_IDENTIFIER_MISMATCH",
          "The tenant identifier and the organisation identifier do not name the same organisation");
    }
    if (reason == null || reason.isBlank()) {
      throw new ValidationException("REASON_REQUIRED", "Say why the organisation is archived");
    }
    if (org.archivedAt() != null) {
      throw new ConflictException("ALREADY_ARCHIVED", "This organisation is already archived");
    }
    boolean someoneElse = memberUserIds.stream().anyMatch(u -> !u.equals(caller));
    if (someoneElse) {
      throw new ConflictException(
          "ORGANISATION_HAS_OTHER_MEMBERS",
          "Only an organisation whose sole member is the platform administrator can be archived");
    }
  }

  /** Restoring: the same administrator and designation rules, and the same two-way naming. */
  static void checkRestore(
      boolean platformAdmin, List<String> archivable, OrganisationRow org, String slug) {
    requirePlatformAdmin(platformAdmin);
    String s = normalise(slug);
    if (s.isEmpty() || archivable == null || !archivable.contains(s)) {
      throw new AuthorisationDeniedException(
          "platform.organisation.archive",
          "This organisation has not been designated for archiving by the operator");
    }
    if (!org.slug().equals(s)) {
      throw new ValidationException(
          "ORGANISATION_IDENTIFIER_MISMATCH",
          "The tenant identifier and the organisation identifier do not name the same organisation");
    }
    if (org.archivedAt() == null) {
      throw new ConflictException("NOT_ARCHIVED", "This organisation is not archived");
    }
  }

  private static void requirePlatformAdmin(boolean platformAdmin) {
    if (!platformAdmin) {
      throw new AuthorisationDeniedException(
          "platform.organisation.archive", "Only platform administrators archive organisations");
    }
  }
}
