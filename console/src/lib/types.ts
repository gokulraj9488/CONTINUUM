/** The read models of the Phase 4 REST API, as the OpenAPI contract (docs/api/openapi.json) defines them. */

export type Priority = "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";

export type InvestigationState =
  | "PROPOSED"
  | "OPEN"
  | "INVESTIGATING"
  | "AWAITING_APPROVAL"
  | "AWAITING_ACTION"
  | "ACTION_CLAIMED"
  | "AWAITING_VERIFICATION"
  | "VERIFIED"
  | "CLOSED";

export type OutcomeKind =
  | "RESOLVED_VERIFIED"
  | "RISK_ACCEPTED"
  | "FALSE_POSITIVE"
  | "DUPLICATE"
  | "SUPERSEDED"
  | "NOT_APPLICABLE";

export type ActionState =
  | "REQUESTED"
  | "IN_PROGRESS"
  | "COMPLETED_CLAIMED"
  | "VERIFIED"
  | "VERIFICATION_FAILED"
  | "WITHDRAWN";

export type ResultKind = "VERIFIED" | "FAILED" | "INCONCLUSIVE";

export type Summary = {
  investigationId: string;
  title: string;
  priority: Priority;
  state: InvestigationState;
  ownerId: string;
};

export type ActionView = {
  actionId: string;
  description: string;
  assigneeId: string;
  acceptanceCriteria?: string;
  dueAt?: string;
  impactClass: Priority;
  state: ActionState;
  requestedBy: string;
  approvalRequestId?: string;
  claimIds: string[];
};

export type ResultView = {
  resultId: string;
  attemptNo: number;
  attemptedAt: string;
  methodUsed: string;
  source: string;
  actorId: string;
  result: ResultKind;
  evidence: Record<string, unknown>;
  failureReason?: string;
};

/** FR-I-14: a tenant's standard actions and verification for a recurring finding type. */
export type TemplateActionSpec = { key: string; description: string; acceptanceCriteria: string; impactClass: string; dueInDays?: number | null };
export type TemplateRequirementSpec = {
  actionKey: string;
  method: string;
  independenceRule: string;
  predicate: Record<string, unknown>;
  timing?: Record<string, unknown>;
  retryPolicy?: Record<string, unknown>;
  required: boolean;
};
export type InvestigationTemplate = {
  templateId: string;
  version: number;
  name: string;
  description?: string | null;
  ruleKey?: string | null;
  hypothesis?: string | null;
  actions: TemplateActionSpec[];
  requirements: TemplateRequirementSpec[];
  retired: boolean;
  recordedBy: string;
  recordedAt: string;
};

export type RequirementView = {
  requirementId: string;
  actionId?: string;
  predicate: Record<string, unknown>;
  method: string;
  independenceRule: string;
  timing?: Record<string, unknown>;
  retryPolicy?: { maxAttempts?: number; intervalSeconds?: number };
  required: boolean;
  latestResult?: ResultKind;
  attempts: number;
  results: ResultView[];
};

export type OutcomeView = {
  outcomeId: string;
  kind: OutcomeKind;
  recordedBy: string;
  recordedAt: string;
  summary?: string;
  approvalId?: string;
  expiryAt?: string;
  referenceId?: string;
};

export type Investigation = {
  investigationId: string;
  title: string;
  priority: Priority;
  state: InvestigationState;
  outcome?: OutcomeKind;
  ownerId: string;
  scopeEntityIds: string[];
  hypothesis?: string;
  findingIds: string[];
  actions: ActionView[];
  requirements: RequirementView[];
  outcomes: OutcomeView[];
  createdAt: string;
  asOf?: string;
  alreadyExisted: boolean;
  /** The version of owner, scope and hypothesis; sent back as expectedVersion with a change. */
  detailsVersion: number;
};

export type EventView = {
  seq: number;
  kind: string;
  actorId: string;
  at: string;
  payload: Record<string, unknown>;
};

export type ApprovalRequest = {
  requestId: string;
  investigationId: string;
  subjectKind: "ACTION" | "OUTCOME" | "EXCEPTION";
  subjectId: string;
  requestedBy: string;
  requestedAt: string;
  decisionPackage: Record<string, unknown>;
  packageHash: string;
  decision?: "APPROVED" | "REJECTED" | null;
  approverId?: string | null;
  decidedAt?: string | null;
};

export type NotificationView = {
  seq: number;
  kind: string;
  investigationId: string;
  subjectId?: string;
  detail: Record<string, unknown>;
  createdAt: string;
};

export type FindingSummary = {
  findingId: string;
  ruleKey: string;
  findingType: string;
  rootEntityId: string;
  episode: number;
  version: number;
  assessment: string;
  severity: Priority;
  confidenceClass: string;
  createdAt: string;
  predecessorId?: string;
};

export type FindingVersion = {
  version: number;
  assessment: string;
  severity: Priority;
  confidenceClass: string;
  confidenceScore?: number;
  affectedEntityIds: string[];
  supportingFactIds: string[];
  evidenceIds: string[];
  detail?: { unknowns?: { code: string; statement: string }[] } & Record<string, unknown>;
};

export type FindingDetail = { summary: FindingSummary; versions: FindingVersion[] };

export type AuditRecord = {
  sequence: number;
  id: string;
  occurredAt: string;
  actorId?: string;
  actorType?: string;
  commandType: string;
  outcome: string;
  correlationId?: string;
  details?: string;
  previousHash?: string;
  recordHash: string;
};

export type AuditVerification = {
  valid: boolean;
  recordsChecked: number;
  headSequence?: number;
  headHash?: string;
  firstFailure?: unknown;
  limitations?: string[];
};

export type Evidence = {
  evidenceId: string;
  evidenceType: string;
  title?: string;
  description?: string;
  sourceSystemKey?: string;
  sourceReference?: string;
  declaredContentHash?: string;
  hashVerified?: boolean;
  capturedAt?: string;
  registeredAt?: string;
  registeredBy?: string;
  retentionClass?: string;
  sensitivity?: string;
  storageStatus?: string;
  erased?: boolean;
  contentType?: string;
  sizeBytes?: number;
};

export type EntityFacts = {
  entityId: string;
  entries: { predicate: string; effective?: { valueJson: string; subjectType?: string } }[];
};

export type ApiProblem = {
  status?: number;
  code?: string;
  title?: string;
  detail?: string;
  violations?: string[];
  correlationId?: string;
  /** Set by the console when no answer arrived and the change may still have been made. */
  outcomeUnknown?: boolean;
};

/** What the console knows about the signed-in person. Display only: the backend decides what they may do. */
export type SessionInfo = {
  authenticated: boolean;
  name: string;
  title?: string;
  role?: string;
  tenant?: string;
  actorId?: string;
  demo: boolean;
  /** actor id to display name, for the people the sign-in file lists in the same tenant (demo only) */
  directory: Record<string, string>;
  harness: boolean;
  /** Present in a self-service demonstration sandbox (one per visitor, fictional data). */
  sandbox?: SandboxInfo;
  /** Present for a product sign-in (CONTINUUM accounts). */
  product?: ProductInfo;
};

export type ProductMembership = {
  membershipId: string;
  tenantId: string;
  slug: string;
  organisationName: string;
  productRole: string;
  status: string;
};

export type ProductInfo = {
  userId: string;
  email: string;
  platformAdmin: boolean;
  mfaEnabled: boolean;
  /** ready: in an organisation; mfa: second factor due; enrol: authenticator required; select: choose an organisation */
  stage: "ready" | "mfa" | "enrol" | "select";
  memberships: ProductMembership[];
  current?: ProductMembership;
  /** The actions the person's roles allow (for showing controls only; the API decides). */
  allowedActions: string[];
};

export type SandboxPersona = { key: string; name: string; title: string; role: string; actorId: string };

export type SandboxInfo = {
  id: string;
  organisation: string;
  expiresAt: string;
  persona: string;
  personas: SandboxPersona[];
};

/* ------------------------------------------------------------------ Phase 5: AI enrichment (advisory) */

export type Capability = "CONSEQUENCE_ANALYSIS" | "SIMILAR_CASES" | "SCOPE_SUGGESTION" | "DRAFT_NARRATIVE" | "DRAFT_ACTIONS" | "ASSURANCE_EXPLANATION";

export type Statement = {
  id: string;
  kind: "CLAIM" | "HYPOTHESIS";
  topic: string;
  text: string;
  citations: string[];
};

/** An alias of the context package resolved to the record it stands for (never sent to a model). */
export type ResolvedAlias = { type: string; id: string; entityId?: string; predicate?: string; ref?: string };

export type EnrichmentContent = {
  schemaVersion: string;
  capability: Capability;
  statements: Statement[];
  uncertainty: { unknowns: string[]; assumptions: string[] };
  comparisons?: { case: string; statementIds: string[] }[];
  suggestions?: { entity: string; statementIds: string[] }[];
  sections?: { heading: string; statementIds: string[] }[];
  resolved: Record<string, ResolvedAlias>;
};

export type Provenance = {
  invocationId: string;
  attempt: number;
  provider: string;
  model: string;
  reportedModelVersion?: string;
  catalogueKey: string;
  templateId: string;
  templateVersion: number;
  packageSha256: string;
  generatedAt: string;
};

export type FeedbackView = {
  feedbackId: string;
  statementId?: string;
  rating: string;
  correctionText?: string;
  raterId: string;
  ratedAt: string;
};

export type Enrichment = {
  enrichmentId: string;
  requestId: string;
  subjectKind: "FINDING" | "INVESTIGATION";
  subjectId: string;
  subjectVersion: number;
  capability: Capability;
  label: string;
  content: EnrichmentContent;
  provenance: Provenance;
  staleness: { stale: boolean; reasons: string[] };
  statementsTotal: number;
  statementsValid: number;
  statementsRejected: number;
  createdAt: string;
  feedback: FeedbackView[];
};

export type AttemptSummary = {
  attempt: number;
  round: number;
  provider: string;
  model: string;
  outcome: string;
  failureCode?: string;
  duplicateCallRisk: boolean;
  startedAt: string;
};

export type EnrichmentRequest = {
  requestId: string;
  subjectKind: string;
  subjectId: string;
  subjectVersion: number;
  capability: Capability;
  origin: "AUTOMATIC" | "HUMAN";
  state: string;
  reason?: string;
  requestedAt: string;
  updatedAt: string;
  attempts: AttemptSummary[];
};

export type CapabilityStatus = { capability: Capability; latestRequest?: EnrichmentRequest | null; latestEnrichment?: Enrichment | null };

export type EnrichmentList = {
  subjectKind: string;
  subjectId: string;
  ai: { globallyEnabled: boolean; tenantEnabled: boolean; budgetState: string };
  capabilities: CapabilityStatus[];
};

export type InvocationTrace = {
  invocationId: string;
  attempt: number;
  round: number;
  provider: string;
  model: string;
  catalogueKey: string;
  templateId: string;
  templateVersion: number;
  templateSha256: string;
  renderedRequestSha256: string;
  routing: { candidates: { catalogueKey: string; provider?: string; model?: string; decision: string }[]; round: number; excludedProviders: string[] };
  parameters: Record<string, unknown>;
  duplicateCallRisk: boolean;
  startedAt: string;
  outcome?: string;
  outcomeCertainty?: string;
  failureCode?: string;
  finishReason?: string;
  reportedModelVersion?: string;
  inputTokens?: number;
  outputTokens?: number;
  usageBasis?: string;
  costUsd?: number;
  latencyMs?: number;
  validationReport?: Record<string, unknown>;
  completedAt?: string;
  rawOutput?: string | null;
};

export type Trace = {
  enrichmentId: string;
  requestId: string;
  capability: Capability;
  packageId: string;
  packageSchema: string;
  retrievalVersion: string;
  packageSha256: string;
  packageSizeChars: number;
  builtAt: string;
  validAt: string;
  knownAt: string;
  modelView: Record<string, unknown>;
  aliasMap: Record<string, ResolvedAlias>;
  redactionReport: Record<string, unknown>;
  truncation: unknown[];
  rawOutputVisible: boolean;
  invocations: InvocationTrace[];
};

export type AiPolicyDocument = {
  enabled: boolean;
  allowedProviders: string[];
  routes: Record<string, string[]>;
  capabilities: Record<string, { enabled: boolean; priority: number }>;
  templateVersions: Record<string, number>;
  residency: { region: string | null };
  personalData: Record<string, "PSEUDONYMISE" | "REDACT">;
  evidenceText: "EXCLUDE" | "TITLES_ONLY" | "INCLUDE";
  humanTextInContext: "EXCLUDE" | "INCLUDE";
  budget: { monthlyTokenCap: number; monthlyCostCapUsd: number; softThresholdPercent: number };
  contextRetentionClass: string;
};

export type AiPolicyView = {
  version: number;
  globallyEnabled: boolean;
  freeTextInclusionPermitted: boolean;
  policy: AiPolicyDocument;
  recordedAt?: string;
  recordedBy?: string;
};

export type AiBudgetView = {
  period: string;
  periodEnd: string;
  state: "NORMAL" | "NEAR_LIMIT" | "EXHAUSTED";
  tokensUsed: number;
  tokenCap: number;
  costUsd: number;
  costCapUsd: number;
  softThresholdPercent: number;
  openReservations: number;
  conservativeCharges: number;
  notice?: string | null;
};

export type CatalogueModel = {
  key: string;
  provider: string;
  modelId: string;
  status: string;
  region?: string | null;
  nativeJsonSchema: boolean;
  priceInputPerMtokUsd: number;
  priceOutputPerMtokUsd: number;
  providerConfigured: boolean;
  circuit: string;
  routable: boolean;
};

export type AiCatalogue = { globallyEnabled: boolean; candidateModelsRoutable: boolean; models: CatalogueModel[] };

export type StaleConclusion = {
  conclusionFactId: string;
  subjectEntityId: string;
  predicate: string;
  basis: string;
  causeFactId: string;
  flaggedAt: string;
};

export type FactView = {
  factId: string;
  kind: string;
  subjectEntityId: string;
  subjectType?: string;
  predicate: string;
  objectEntityId?: string;
  objectType?: string;
  valueJson?: string | null;
  validFrom?: string;
  validTo?: string | null;
  recordedAt: string;
  basis: string;
  confidence: string;
  sourceSystemKey?: string | null;
  sourceRecordRef?: string | null;
  actorType?: string | null;
  timePrecision?: string | null;
  erased?: boolean;
  supersededAtKnown?: string | null;
  supersededLaterAt?: string | null;
};

export type Supersession = {
  supersessionId: string;
  supersededFactId: string;
  supersedingFactId: string;
  overlapFrom?: string | null;
  overlapTo?: string | null;
  reason: string;
  recordedAt: string;
};

export type FactConflict = {
  conflictId: string;
  existingFactId: string;
  newFactId: string;
  overlapFrom?: string | null;
  overlapTo?: string | null;
  kind: string;
  recordedAt: string;
};

export type FactDetail = {
  fact: FactView;
  evidenceIds: string[];
  dependsOn: string[];
  supersessions?: Supersession[];
  conflicts?: FactConflict[];
};

/** One predicate (and object) of an entity at a point in time, as the memory resolves it. */
export type ResolvedEntry = {
  predicate: string;
  objectEntityId?: string | null;
  status: "RESOLVED" | "DISPUTED";
  effective?: FactView | null;
  competing: FactView[];
  corroborating: FactView[];
  contested: FactView[];
};

/** GET /memory/entities/{id}/facts: the bitemporal point-in-time view of one entity. */
export type PointInTimeView = {
  entityId: string;
  mode: "CURRENT" | "WORLD_AT" | "KNEW_AT";
  validAt?: string | null;
  knownAt?: string | null;
  entries: ResolvedEntry[];
  supersededFacts: FactView[];
  learnedLaterFacts: FactView[];
};

export type EntityRecord = { id: string; type: string; createdAt: string };
