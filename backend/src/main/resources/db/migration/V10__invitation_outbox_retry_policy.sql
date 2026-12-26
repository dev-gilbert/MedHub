-- Phase 1.5: bounded retry policy for invitation delivery.
ALTER TABLE invitation_delivery_outbox
    ADD COLUMN max_attempts INTEGER NOT NULL DEFAULT 8
        CHECK (max_attempts BETWEEN 1 AND 20);

CREATE INDEX idx_invitation_outbox_expired_leases
    ON invitation_delivery_outbox (lease_expires_at)
    WHERE status = 'PROCESSING';
