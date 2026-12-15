-- FR-I-12: AI may draft remediation action descriptions for an investigation, always labelled as a
-- draft and only on a person's request. One more bounded capability of the existing enrichment
-- pipeline, on the existing INVESTIGATION subject kind. Nothing here touches an investigation table:
-- the AI actor still holds no investigation permission, so a draft can never create, assign or
-- complete an action or move an investigation (see AiActorPolicyIT and
-- EnrichmentNeverChangesStateIT).
ALTER TABLE enrichment.request DROP CONSTRAINT request_capability_check;
ALTER TABLE enrichment.request ADD CONSTRAINT request_capability_check
  CHECK (capability IN ('CONSEQUENCE_ANALYSIS', 'SIMILAR_CASES', 'SCOPE_SUGGESTION',
                        'DRAFT_NARRATIVE', 'DRAFT_ACTIONS', 'ASSURANCE_EXPLANATION'));
