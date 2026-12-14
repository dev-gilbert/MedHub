-- Add the tenant/id candidate key required by tenant-aware foreign keys.
ALTER TABLE tenant_invitations
    ADD CONSTRAINT uq_tenant_invitations_tenant_id UNIQUE (tenant_id, id);
