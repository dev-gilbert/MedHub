package rw.medhub.platform.audit;

import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import rw.medhub.platform.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Appends security and administrative audit events inside the active tenant
 * transaction. Never place patient or clinical payloads in metadata.
 */
@Service
public class AuditEventService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AuditEventService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public UUID record(
            String action,
            String resourceType,
            String resourceId,
            Outcome outcome,
            String reasonCode,
            String correlationId,
            UUID facilityId,
            Map<String, Object> metadata) {

        UUID tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Tenant context is required to write a tenant audit event");
        }
        if (!StringUtils.hasText(action) || !StringUtils.hasText(resourceType) || outcome == null) {
            throw new IllegalArgumentException("Audit action, resource type and outcome are required");
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            throw new IllegalStateException("Authenticated OIDC principal is required for audit events");
        }

        var jwt = jwtAuthentication.getToken();
        String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
        String subject = jwt.getSubject();
        if (!StringUtils.hasText(issuer) || !StringUtils.hasText(subject)) {
            throw new IllegalStateException("OIDC issuer and subject are required for audit events");
        }

        UUID actorUserId = jdbcTemplate.queryForObject("""
                select app_user.id
                from app_users app_user
                join tenant_memberships membership on membership.user_id = app_user.id
                where membership.tenant_id = ?
                  and membership.membership_status = 'ACTIVE'
                  and app_user.status = 'ACTIVE'
                  and app_user.identity_issuer = ?
                  and app_user.identity_subject = ?
                """, UUID.class, tenantId, issuer, subject);

        String metadataJson;
        try {
            metadataJson = objectMapper.writeValueAsString(metadata == null ? Map.of() : metadata);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Audit metadata could not be serialized", exception);
        }

        return jdbcTemplate.queryForObject("""
                insert into audit_events (
                    tenant_id, actor_user_id, facility_id, action, resource_type,
                    resource_id, outcome, reason_code, correlation_id, metadata
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                returning id
                """,
                UUID.class,
                tenantId,
                actorUserId,
                facilityId,
                action,
                resourceType,
                resourceId,
                outcome.name(),
                reasonCode,
                correlationId,
                metadataJson);
    }

    public enum Outcome {
        SUCCESS,
        DENIED,
        FAILURE
    }
}
