-- V018: a change in a source's health can trigger reassessment of open findings (P3-AC-07). V014 did not
-- list HEALTH among the evaluation trigger kinds; this widens the check. Forward-only: V014 is not edited.
ALTER TABLE intelligence.evaluation DROP CONSTRAINT evaluation_trigger_kind_check;
ALTER TABLE intelligence.evaluation ADD CONSTRAINT evaluation_trigger_kind_check CHECK (
  trigger_kind IN ('EVENT', 'FACT', 'DUE', 'REASSESSMENT', 'REVIEW', 'MANUAL', 'HEALTH'));
