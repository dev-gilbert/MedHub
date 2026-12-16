package rw.medhub.platform.tenant;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

public class TenantMembershipFilter extends OncePerRequestFilter {

    public static final String TENANT_HEADER = "X-Tenant-ID";

    private final TenantMembershipVerifier membershipVerifier;

    public TenantMembershipFilter(TenantMembershipVerifier membershipVerifier) {
        this.membershipVerifier = membershipVerifier;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.equals("/api/v1/system/health")
                || path.startsWith("/actuator/health")
                || path.equals("/actuator/prometheus")
                || ("POST".equals(request.getMethod()) && path.equals("/api/v1/invitations/accept"))
                || ("POST".equals(request.getMethod()) && path.equals("/api/v1/onboarding/organizations"))
                || ("GET".equals(request.getMethod()) && path.equals("/api/v1/identity/organizations"));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Bearer authentication required");
            return;
        }

        String requestedTenant = request.getHeader(TENANT_HEADER);
        if (requestedTenant == null || requestedTenant.isBlank()) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "X-Tenant-ID header is required");
            return;
        }

        final UUID tenantId;
        try {
            tenantId = UUID.fromString(requestedTenant);
        } catch (IllegalArgumentException exception) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "X-Tenant-ID must be a UUID");
            return;
        }

        var token = jwtAuthentication.getToken();
        String issuer = token.getIssuer() == null ? null : token.getIssuer().toString();
        String subject = token.getSubject();

        if (!membershipVerifier.isActiveMember(tenantId, issuer, subject)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "No active membership for selected organization");
            return;
        }

        TenantContext.setTenantId(tenantId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}
