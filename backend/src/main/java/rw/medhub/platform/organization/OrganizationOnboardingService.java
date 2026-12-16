package rw.medhub.platform.organization;

import java.util.Locale;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.StringUtils;

/** Creates the first tenant through a narrowly scoped database capability. */
@Service
public class OrganizationOnboardingService {
    private final JdbcTemplate jdbc;

    public OrganizationOnboardingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public OnboardingResult onboard(OnboardingRequest request, Jwt jwt) {
        if (jwt == null || !Boolean.TRUE.equals(jwt.getClaims().get("email_verified"))) {
            throw new SecurityException("A verified OIDC email is required for organization onboarding");
        }
        String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
        String subject = jwt.getSubject();
        String email = jwt.getClaimAsString("email");
        String displayName = jwt.getClaimAsString("name");
        if (!StringUtils.hasText(issuer) || !StringUtils.hasText(subject)
                || !validEmail(email)) {
            throw new SecurityException("A verified OIDC identity with an email is required");
        }

        return jdbc.queryForObject("""
            select * from public.medhub_onboard_organization(
                ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
            )
            """, (rs, row) -> new OnboardingResult(
                rs.getObject("organization_id", UUID.class),
                rs.getObject("facility_id", UUID.class),
                rs.getObject("department_id", UUID.class),
                rs.getObject("service_point_id", UUID.class),
                rs.getObject("membership_id", UUID.class),
                rs.getObject("owner_role_id", UUID.class),
                rs.getObject("facility_admin_role_id", UUID.class),
                "ACTIVE"
            ),
            request.legalName().trim(),
            request.displayName().trim(),
            request.countryCode().trim().toUpperCase(Locale.ROOT),
            clean(request.registrationNumber()),
            clean(request.taxIdentificationNumber()),
            clean(request.contactEmail()),
            clean(request.contactPhone()),
            request.facilityCode().trim().toUpperCase(Locale.ROOT),
            request.facilityName().trim(),
            request.facilityType().trim().toUpperCase(Locale.ROOT),
            clean(request.facilityAddress()),
            clean(request.facilityDistrict()),
            clean(request.facilityProvince()),
            clean(request.facilityPhone()),
            clean(request.facilityEmail()),
            issuer,
            subject,
            email.trim().toLowerCase(Locale.ROOT),
            clean(displayName));
    }

    private boolean validEmail(String value) {
        return StringUtils.hasText(value) && value.length() <= 320
            && value.trim().matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    }

    private String clean(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    public record OnboardingRequest(
        String legalName, String displayName, String countryCode,
        String registrationNumber, String taxIdentificationNumber,
        String contactEmail, String contactPhone,
        String facilityCode, String facilityName, String facilityType,
        String facilityAddress, String facilityDistrict, String facilityProvince,
        String facilityPhone, String facilityEmail
    ) {}

    public record OnboardingResult(
        UUID organizationId, UUID facilityId, UUID defaultDepartmentId,
        UUID defaultServicePointId, UUID ownerMembershipId,
        UUID ownerRoleId, UUID facilityAdminRoleId, String status
    ) {}
}
