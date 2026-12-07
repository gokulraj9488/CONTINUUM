-- AP-3: dedicated AI assurance explanation (ADR-033). One more bounded capability and one more
-- subject kind of the existing enrichment pipeline. Nothing here touches an assurance table: the
-- explanation is stored beside the run it explains and has no path back into it.
ALTER TABLE enrichment.request DROP CONSTRAINT request_subject_kind_check;
ALTER TABLE enrichment.request ADD CONSTRAINT request_subject_kind_check
  CHECK (subject_kind IN ('FINDING', 'INVESTIGATION', 'ASSURANCE_RUN'));
ALTER TABLE enrichment.request DROP CONSTRAINT request_capability_check;
ALTER TABLE enrichment.request ADD CONSTRAINT request_capability_check
  CHECK (capability IN ('CONSEQUENCE_ANALYSIS', 'SIMILAR_CASES', 'SCOPE_SUGGESTION',
                        'DRAFT_NARRATIVE', 'ASSURANCE_EXPLANATION'));
ALTER TABLE enrichment.enrichment DROP CONSTRAINT enrichment_subject_kind_check;
ALTER TABLE enrichment.enrichment ADD CONSTRAINT enrichment_subject_kind_check
  CHECK (subject_kind IN ('FINDING', 'INVESTIGATION', 'ASSURANCE_RUN'));
