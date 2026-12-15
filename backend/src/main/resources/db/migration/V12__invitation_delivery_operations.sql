-- Phase 1.8: invitation delivery operations, queue telemetry and worker heartbeats.
INSERT INTO permission_catalog (permission_key, description) VALUES
 ('invitation.operations.read', 'Inspect invitation delivery queue health and dead letters'),
 ('invitation.delivery.replay', 'Replay eligible dead-lettered invitation deliveries'),
 ('invitation.delivery.cancel', 'Cancel pending, retrying or dead-lettered invitation deliveries')
ON CONFLICT (permission_key) DO NOTHING;

CREATE TABLE invitation_worker_heartbeats (
    tenant_id UUID NOT NULL REFERENCES organizations(id),
    worker_id VARCHAR(120) NOT NULL,
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_poll_at TIMESTAMPTZ,
    last_success_at TIMESTAMPTZ,
    last_failure_code VARCHAR(120),
    PRIMARY KEY (tenant_id, worker_id)
);
ALTER TABLE invitation_worker_heartbeats ENABLE ROW LEVEL SECURITY;
ALTER TABLE invitation_worker_heartbeats FORCE ROW LEVEL SECURITY;
CREATE POLICY invitation_worker_heartbeats_tenant_isolation
 ON invitation_worker_heartbeats
 USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
 WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE ON invitation_worker_heartbeats TO medhub_worker;
GRANT SELECT ON invitation_worker_heartbeats TO medhub_app;

CREATE INDEX idx_invitation_outbox_dead_letter
 ON invitation_delivery_outbox (tenant_id, updated_at DESC)
 WHERE status = 'DEAD_LETTER';
CREATE INDEX idx_invitation_outbox_delivery_latency
 ON invitation_delivery_outbox (tenant_id, delivered_at)
 WHERE status = 'DELIVERED';

COMMENT ON TABLE invitation_worker_heartbeats IS
 'Tenant-scoped worker liveness. Contains operational identifiers only, never invitation or patient data.';
