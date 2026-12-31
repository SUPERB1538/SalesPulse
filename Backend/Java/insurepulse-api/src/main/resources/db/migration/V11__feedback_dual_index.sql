-- Backfill previously confirmed events in Flyway's transaction. The dispatcher
-- needs the author to re-enter normal RLS, never a bypass on the feedback text.
ALTER TABLE feedback_outbox ADD COLUMN actor uuid;
CREATE POLICY event_migrate ON feedback_outbox FOR ALL USING (true);
CREATE POLICY audit_migrate ON feedback_audit FOR SELECT USING (true);
UPDATE feedback_outbox o SET actor = a.actor FROM feedback_audit a
WHERE (o.tenant_id, o.feedback_id, o.revision_no) = (a.tenant_id, a.feedback_id, a.revision_no);
DROP POLICY event_migrate ON feedback_outbox;
DROP POLICY audit_migrate ON feedback_audit;

ALTER TABLE feedback_outbox
    ALTER COLUMN actor SET NOT NULL,
    ALTER COLUMN actor SET DEFAULT nullif(current_setting('insurepulse.account_id', true), '')::uuid,
    ADD FOREIGN KEY (tenant_id, actor) REFERENCES account,
    DROP CONSTRAINT feedback_outbox_state_check,
    ADD COLUMN lease_id uuid UNIQUE,
    ADD COLUMN lease_until timestamptz,
    ADD COLUMN available_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    ADD COLUMN attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    ADD COLUMN indexed_at timestamptz,
    ADD COLUMN model text,
    ADD CHECK (state IN ('PENDING','INDEXING','READY','CLEANUP','PURGING','PURGED','FAILED')),
    ADD CHECK ((state IN ('INDEXING','PURGING')) = (lease_id IS NOT NULL)),
    ADD CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    ADD CHECK ((state = 'READY') = (indexed_at IS NOT NULL)),
    ADD CHECK ((state = 'READY') = (model IS NOT NULL));
CREATE INDEX feedback_work_due ON feedback_outbox (available_at, created_at)
    WHERE state NOT IN ('PURGED','FAILED');

CREATE POLICY feedback_dispatch_read ON feedback_outbox FOR SELECT USING (
    current_setting('insurepulse.feedback_dispatch', true) = 'on'
);
CREATE POLICY feedback_dispatch_write ON feedback_outbox FOR UPDATE USING (
    current_setting('insurepulse.feedback_dispatch', true) = 'on'
) WITH CHECK (current_setting('insurepulse.feedback_dispatch', true) = 'on');
-- A manager may see readiness only for the records they can still read.
CREATE POLICY feedback_ready_read ON feedback_outbox FOR SELECT USING (
    state = 'READY' AND (tenant_id, feedback_id) IN (SELECT tenant_id, id FROM feedback)
);
-- Intersect search hits with this view again before returning evidence.
-- A newer confirmation invalidates every previous version immediately.
CREATE VIEW feedback_index_ready WITH (security_invoker = true) AS
SELECT r.tenant_id, r.feedback_id, r.revision_no, o.model, o.indexed_at
FROM feedback_revision r JOIN feedback_outbox o USING (tenant_id, feedback_id, revision_no)
WHERE o.state = 'READY' AND NOT EXISTS (
    SELECT FROM feedback_revision n WHERE n.tenant_id = r.tenant_id
        AND n.feedback_id = r.feedback_id AND n.revision_no > r.revision_no
);
