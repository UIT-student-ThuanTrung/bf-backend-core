-- F-01 foundation: a branch commit order shared by every local stock writer.
-- This is deliberately not a watermark for external Order/outbox streams.
CREATE TABLE inventory_branch_revisions (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0),
    PRIMARY KEY (tenant_id, branch_id)
);
CREATE TABLE inventory_local_changes (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    revision BIGINT NOT NULL,
    movement_id BIGINT NOT NULL REFERENCES stock_movements(movement_id),
    PRIMARY KEY (tenant_id, branch_id, revision),
    UNIQUE (movement_id)
);

DO $$ DECLARE tab TEXT; BEGIN
    FOREACH tab IN ARRAY ARRAY['inventory_branch_revisions','inventory_local_changes'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I USING(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid) WITH CHECK(tenant_id=nullif(current_setting(''app.tenant_id'',true),'''')::uuid)',tab);
        EXECUTE format('CREATE POLICY branch_isolation ON %I AS RESTRICTIVE USING(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid) WITH CHECK(branch_id=nullif(current_setting(''app.branch_id'',true),'''')::uuid)',tab);
    END LOOP;
END; $$;

CREATE FUNCTION record_inventory_local_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE next_revision BIGINT;
BEGIN
    -- Same lock as InventoryRepository.lockBranch. Services acquire it BEFORE
    -- document/ingredient locks. The trigger also guards native SQL insertions.
    PERFORM pg_advisory_xact_lock(hashtextextended(
        NEW.tenant_id::text || ':' || NEW.branch_id::text || ':INVENTORY_BRANCH',0));
    INSERT INTO inventory_branch_revisions(tenant_id,branch_id,revision)
        VALUES(NEW.tenant_id,NEW.branch_id,1)
        ON CONFLICT(tenant_id,branch_id) DO UPDATE
        SET revision=inventory_branch_revisions.revision+1
        RETURNING revision INTO next_revision;
    INSERT INTO inventory_local_changes(tenant_id,branch_id,revision,movement_id)
        VALUES(NEW.tenant_id,NEW.branch_id,next_revision,NEW.movement_id);
    RETURN NEW;
END; $$;
CREATE TRIGGER inventory_local_change AFTER INSERT ON stock_movements
    FOR EACH ROW EXECUTE FUNCTION record_inventory_local_change();
CREATE TRIGGER immutable_inventory_local_change BEFORE UPDATE OR DELETE ON inventory_local_changes
    FOR EACH ROW EXECUTE FUNCTION reject_inventory_history_change();

-- No backfill from movement_id or timestamps: legacy data has no proven commit
-- cursor. Certification/cutover must explicitly account for that history.
