-- V017: dry-run and replay scan recorded facts by predicate and time. Without this index that scan reads
-- the whole fact table; with it, a window of history is an index range scan. The cost is one more index on
-- the write path, which the Phase 3 benchmark measures.
CREATE INDEX fact_by_predicate_time ON memory.fact (tenant_id, predicate, recorded_at);
