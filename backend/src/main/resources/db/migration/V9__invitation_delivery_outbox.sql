-- Phase 1.4: tenant-scoped transactional delivery outbox.
-- Invitation secrets are encrypted by the application before insertion. The
-- database never receives plaintext invitation tokens.
-- Add the tenant-aware candidate key before creating the composite foreign key.
ALTER TABLE tenant_invitations
    ADD CONSTRAINT uq_tenant_invitations_tenant_id UNIQUE (tenant_id, id);

CREATE TABLE invitation_delivery_outbox (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    invitation_id UUID NOT NULL,
    event_type VARCHAR(80) NOT NULL CHECK (event_type = 'INVITATION_CREATED'),
    recipient_email VARCHAR(320) NOT NULL,
    payload_ciphertext BYTEA NOT NULL,
    encryption_key_version VARCHAR(40) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'PROCESSING', 'RETRY', 'DELIVERED', 'DEAD_LETTER', 'CANCELLED')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_owner VARCHAR(120),
    lease_expires_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ,
    payload_erased_at TIMESTAMPTZ,
    last_error_code VARCHAR(120),
    idempotency_key VARCHAR(160) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, invitation_id)
        REFERENCES tenant_invitations (tenant_id, id),
    CHECK (
        (status = 'PROCESSING' AND lease_owner IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR status <> 'PROCESSING'
    ),
    CHECK (
        (status = 'DELIVERED' AND delivered_at IS NOT NULL)
        OR status <> 'DELIVERED'
    )
);

CREATE INDEX idx_invitation_outbox_pending
    ON invitation_delivery_outbox (next_attempt_at, created_at)
    WHERE status IN ('PENDING', 'RETRY');
CREATE INDEX idx_invitation_outbox_tenant
    ON invitation_delivery_outbox (tenant_id, created_at DESC);

ALTER TABLE invitation_delivery_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE invitation_delivery_outbox FORCE ROW LEVEL SECURITY;
CREATE POLICY invitation_delivery_outbox_tenant_isolation
    ON invitation_delivery_outbox
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

COMMENT ON TABLE invitation_delivery_outbox IS
    'Encrypted, tenant-scoped invitation delivery intent. Never store plaintext invitation tokens.';
