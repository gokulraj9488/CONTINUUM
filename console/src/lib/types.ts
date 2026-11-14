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
};
