-- Phase 1.8: retain cumulative delivery failure telemetry after successful retries.
ALTER TABLE invitation_delivery_outbox
    ADD COLUMN failure_count INTEGER NOT NULL DEFAULT 0
        CHECK (failure_count >= 0);
CREATE INDEX idx_invitation_outbox_failures
    ON invitation_delivery_outbox (tenant_id, last_error_code)
    WHERE failure_count > 0;
