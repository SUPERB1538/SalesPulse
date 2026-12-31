-- A1 readers already see READY via V11. Show pending, retry and terminal
-- states under the same live ACL, without granting access to an active lease.
CREATE POLICY feedback_progress_read ON feedback_outbox FOR SELECT USING (
    lease_id IS NULL AND state <> 'READY'
    AND (tenant_id, feedback_id) IN (SELECT tenant_id, id FROM feedback)
);
