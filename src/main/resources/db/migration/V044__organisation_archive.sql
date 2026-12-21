-- V044: a reversible archive for an organisation (docs/ORGANISATION_ARCHIVE.md).
--
-- An organisation cannot be deleted: its tenant data and its audit chain are append-only by design, and removing the
-- tenant would mean disabling those protections. Archiving only hides the organisation: it leaves the organisation
-- picker, no access token is minted for it and no invitation to it can be accepted. Nothing in the tenant's schemas is
-- touched, so its audit chain stays intact and verifiable, and restoring it is one update. Who archived it, when and why
-- is also recorded in identity.event, which is append-only and survives a restore.
--
-- Only the identity role reads or writes these columns (it already holds UPDATE on the table). Existing rows keep NULL
-- in all three: no existing organisation changes.

ALTER TABLE identity.organisation
  ADD COLUMN archived_at     timestamptz,
  ADD COLUMN archived_by     uuid REFERENCES identity.user_account (id),
  ADD COLUMN archive_reason  text,
  ADD CONSTRAINT organisation_archive_complete CHECK (
    (archived_at IS NULL AND archived_by IS NULL AND archive_reason IS NULL)
    OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND length(archive_reason) BETWEEN 1 AND 300));
