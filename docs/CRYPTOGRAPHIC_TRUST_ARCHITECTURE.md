# Cryptographic trust: signatures and replayable decision records

Status: **implemented and tested**. Active in every environment that runs this version, including the reviewer
demonstration (local signing key on the demo host). AWS KMS signing is **implemented and unit-tested against a
simulated KMS; not externally configured** (no KMS key exists yet).

**What a signature means.** A valid signature shows that the signed record has not changed since it was signed, and
that it was signed with that key. **It does not show that the record is correct**, that a recommendation was right, or
that a claim is true. Every verification answer in the API and the console carries this statement.

## What is signed

| Record type | Table | Why |
|---|---|---|
| `memory.evidence` | evidence registration | provenance of what the memory relies on |
| `investigation.claim` | claims ("I did it") | what a person asserted, and when |
| `investigation.verification_result` | independent read-back results | the proof that a claim was checked |
| `investigation.approval` | approval decisions | a human decision, with the package hash the approver saw |
| `investigation.outcome` | investigation outcomes | how an investigation ended |
| `enrichment.enrichment` | AI recommendations | exactly what the model produced (after validation) |
| `enrichment.feedback` | human review of a recommendation | the human disposition |
| `trust.decision_record` | decision records | the replayable record itself |

Signing is requested by **database triggers** (V027) on these tables, in the same transaction as the insert, so no
write path can skip it. The trigger adds an outbox event; the two-phase handler `trust.sign` reads the stored row,
computes its canonical form and digest (transaction 1), signs **outside any transaction** (a KMS call is a network
call), and stores the signature (transaction 2). Each step is an audited command, which is the signing audit trail.
Signatures live in `trust.signature`, apart from the records (append-only, row-level security).

## Canonical form, algorithm and keys

- **Canonical form `cjson-1`**: the row as `to_jsonb` read in UTC, re-serialised with object keys sorted, no
  whitespace, minimal string escaping, exact numbers. Digest: SHA-256.
- **Algorithm**: ECDSA P-256 with SHA-256 (ES256), DER signature over the digest. A signature is identical to
  `SHA256withECDSA` over the canonical bytes, so a third party can verify it with standard tools and the public key.
- **Key registry** (`trust.signing_key`, `trust.signing_key_event`, append-only): key id, algorithm, public key, backend
  and a reference to the private key (never the key). Status is the latest event: ACTIVE, RETIRED or REVOKED.
- **Backends**: `LOCAL` (private keys are versions of the secret `trustsigning`, PKCS#8, held only on the host) and
  `AWS_KMS` (`continuum.trust.backend=AWS_KMS`, `kms-key-id`; key spec ECC_NIST_P256, usage SIGN_VERIFY; the instance
  role needs `kms:Sign` and `kms:GetPublicKey` on that key; the digest is sent with MessageType DIGEST).
- **Rotation**: add a new version of the secret (or point at a new KMS key) and restart. At startup the new key is
  registered and becomes ACTIVE; the previous one becomes RETIRED (reason ROTATED) and **still verifies everything it
  signed**.
- **Revocation** (platform administrators, `POST /api/v1/identity/platform/signing-keys/{kid}/revoke`): reasons
  COMPROMISED, ADMINISTRATIVE, SUPERSEDED. A revoked key signs nothing more. Signatures by a key revoked as
  **COMPROMISED are reported as untrusted** (anyone holding the key could have made them); other revocations leave
  signatures made before the revocation valid.
- Public keys are published without authentication: `GET /api/v1/trust/public-keys` (PEM).

## Verification results

`POST /api/v1/trust/verify {recordType, recordId}` recomputes the canonical digest of the stored record and checks the
signature with the recorded key:

| Status | Meaning |
|---|---|
| VALID | unchanged since signing; the key status (ACTIVE, RETIRED, or revoked later for a non-compromise reason) is shown |
| PENDING | written, not signed yet (signing runs shortly after) |
| TAMPERED | the record differs from what was signed |
| ERASED_AFTER_SIGNING | personal content was lawfully erased (the erasure is recorded); the original can no longer be re-checked |
| SIGNATURE_INVALID | the signature does not verify, or was made after its key was revoked |
| KEY_COMPROMISED | the key was revoked as compromised: not trusted |
| RECORD_MISSING | no such record in this organisation (another organisation's records are invisible) |

## Replayable decision records

Captured automatically (trigger plus the `trust.decision.capture` handler) when a person reviews an AI recommendation,
decides an approval or records an investigation outcome. The record **references** stored provenance and fingerprints
rather than copying it:

- the recommendation or decision package: the enrichment (its canonical digest, capability, content) or the approval
  request (package hash) or the outcome;
- the context the model saw: context package id and content SHA-256, schema and retrieval versions;
- the model: provider, catalogue key, model id, prompt template id, version and SHA-256, rendered request SHA-256, and
  whether it was the deterministic test model;
- the rules and evidence: each related finding's rule key and version, and its cited evidence;
- the tenant policy version, the reviewer, the disposition, the time;
- written reasons (a justification, a correction) are **referenced, not copied**, so erasure keeps working;
- a SHA-256 snapshot digest, and the record's own signature.

**Replay** (`POST /api/v1/trust/decisions/{id}/replay`) re-computes the snapshot digest, verifies the decision
record's signature and the decided record's signature, re-computes the AI recommendation's fingerprint and verifies its
signature, checks the context package fingerprint, checks the approver saw the requested package, verifies each cited
evidence signature, and **re-runs each deterministic rule at its recorded version** on its stored evaluations (the
existing replay machinery; requires `replay.run`). Verdict: INTACT or ALTERED, with each check. **Replay never asks an
AI model again**: a model's answer is not reproducible, and regenerating it would not be a replay.

## Tests

`TrustIT` (5, on a demonstration sandbox seeded through the real pipeline): records signed as written; decision records
captured with provenance; replay INTACT; superuser tampering detected (TAMPERED, replay ALTERED); forged signature
detected; rotation (old signatures VALID under a RETIRED key, new records under the new key); compromised key; another
organisation sees RECORD_MISSING. `TrustCryptoTest` (4): canonical form, sign/verify and wrong key, rotation, KMS signer
against a simulated KMS client. `MigrationUpgradeIT`: triggers and row-level security after upgrading a V024 database.

## Limits

- The audit hash chain is still not anchored externally (unchanged); signatures make individual records
  tamper-evident, not the absence of records.
- A database superuser can still delete a record together with its signature; deletion is detectable only by
  comparing with an exported copy (investigation export includes hashes).
- Existing records written before V027 are not signed retroactively.
- AWS KMS has not been exercised against a real key (external).
