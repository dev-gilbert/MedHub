package rw.medhub.platform.identity;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdentityOrganizationService {
    private final JdbcTemplate jdbc;

    public IdentityOrganizationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<OrganizationOption> listForIdentity(Jwt jwt) {
        if (jwt == null || jwt.getIssuer() == null || jwt.getSubject() == null
                || jwt.getSubject().isBlank()) {
            throw new SecurityException("A verified OIDC identity is required");
        }
        return jdbc.query("""
            select organization_id, display_name, country_code
              from medhub_list_identity_organizations(?, ?)
             order by display_name
            """, (rs, row) -> new OrganizationOption(
                rs.getObject("organization_id", UUID.class),
                rs.getString("display_name"),
                rs.getString("country_code")),
            jwt.getIssuer().toString(), jwt.getSubject());
    }

    public record OrganizationOption(UUID id, String displayName, String countryCode) {}
}
