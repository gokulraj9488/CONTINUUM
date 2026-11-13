-- V019: incoming relationship reads by predicate.
--
-- Rule evaluation reads "the facts of one predicate that point at this entity" (for example the controls that
-- protect an asset). A shared asset can have ten thousand incoming grants, and the previous index
-- (tenant_id, object_entity_id) had to visit every one of them to find the few of the wanted predicate.
-- This index adds the predicate, so that read touches only the matching entries. It replaces fact_by_object:
-- every query that used the two-column index can use the first two columns of this one, so keeping both
-- would only cost every fact write a second index insertion.

CREATE INDEX fact_by_object_predicate
  ON memory.fact (tenant_id, object_entity_id, predicate)
  WHERE object_entity_id IS NOT NULL;

DROP INDEX memory.fact_by_object;
