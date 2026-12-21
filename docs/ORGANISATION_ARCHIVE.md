# Organisation archive

## Why archive, not delete

Each organisation is a row in `identity.organisation` plus a tenant in `platform.tenant`. Tenant tables are insert-only
with forced row-level security, reject-mutation triggers and a per-tenant audit hash chain, and `identity.event` is
append-only. A hard delete would require disabling those protections and would break audit integrity. An archive hides the
organisation and blocks access while leaving every record intact, and it can be reversed.

## What an archive does

- Sets `archived_at`, `archived_by` and `archive_reason` on `identity.organisation` (migration V044; existing rows stay NULL).
- Removes the organisation from the picker (`choicesFor`), refuses new access tokens and refuses invitations to it.
- Keeps the slug reserved, so it cannot be reused.
- Records `ORGANISATION_ARCHIVED` (and `ORGANISATION_RESTORED`) in `identity.event`.
- An access token issued before the archive stays valid until it expires (5 minutes).

## Safeguards

1. Platform administrator only.
2. The slug must be listed in `continuum.identity.archivable-organisations` (empty by default, so nothing can be archived
   until the operator names it). Exact match after trimming and lower-casing; no prefixes or patterns.
3. `tenantId` and `slug` must name the same organisation, and the typed confirmation must equal the slug.
4. A reason (1 to 300 characters) is required.
5. The caller must be the organisation's only active member.
6. An organisation already archived is refused; restore requires the same checks and an archived organisation.

`northwind-demo` and `northwind-holdings` are protected because the operator never lists them.

## Endpoints (session header and console key)

- `POST /api/v1/identity/organisations/archive` with `tenantId`, `slug`, `confirmSlug`, `reason`.
- `POST /api/v1/identity/organisations/restore` with `tenantId`, `slug`.

## The exact setting

The list is bound from `continuum.identity.archivable-organisations` (the `archivableOrganisations` component of
`IdentityProperties`, prefix `continuum.identity`). As an environment variable on the API service, Spring removes the
dashes and writes the list index after an underscore:

    CONTINUUM_IDENTITY_ARCHIVABLEORGANISATIONS_0=<exact slug>

`CONTINUUM_IDENTITY_ARCHIVABLEORGANISATIONS=<slug>` (no index, comma-separated for several) also binds. Both forms are
proven by `ArchivableOrganisationsBindingTest`, which uses the application's own binder, as the empty default, and that a
misspelt name binds nothing. The API must be restarted for the setting to apply. Leave it unset except while archiving.

## Proposed cleanup of the accidental hosted organisation (not performed)

Only the accidental organisation, shown in the picker as `platform.admin@acceptance.test`, may be archived. `Northwind
Holdings` and `northwind-demo` must stay.

1. Review and deploy this change to the API (migration V044 only adds columns). Nothing is archived by deploying.
2. In the hosted Archive control, read the accidental organisation's exact slug and tenant identifier, and confirm they are
   not those of `Northwind Holdings` or `northwind-demo`.
3. Set `CONTINUUM_IDENTITY_ARCHIVABLEORGANISATIONS_0` on the API to that slug and restart it.
4. As the platform administrator, choose it in the Archive control, type the slug and a reason, and submit.
5. Confirm it left the picker and that `Northwind Holdings` and `northwind-demo` are unchanged.
6. Remove the setting again. Restore is available through the API if needed.
