package rw.medhub.platform.organization;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class OrganizationOnboardingIntegrationTest {
    @Autowired OrganizationOnboardingService onboarding;
    @Autowired OrganizationAdministrationService administration;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @AfterEach
    void clearContexts() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void verifiedIdentityCanCreateOrganizationAndConfigureItsFacility() {
        String issuer = "https://identity.medhub.test";
        String subject = "onboarding-" + UUID.randomUUID();
        String email = "owner-" + UUID.randomUUID() + "@example.test";
        Jwt jwt = Jwt.withTokenValue("synthetic-onboarding-token")
            .header("alg", "none").issuer(issuer).subject(subject)
            .claim("email_verified", true).claim("email", email).claim("name", "Test Owner").build();

        var result = onboarding.onboard(new OrganizationOnboardingService.OnboardingRequest(
            "MedHub Integration Test Ltd", "MedHub Integration Test", "RW",
            "REG-" + UUID.randomUUID(), null, email, "+250780000000",
            "MAIN-" + UUID.randomUUID().toString().substring(0, 8), "Main Clinic", "CLINIC",
            "Kigali", "Gasabo", "Kigali City", "+250780000000", email
        ), jwt);

        assertEquals("ACTIVE", result.status());
        assertNotNull(result.organizationId());
        assertNotNull(result.facilityId());
        assertNotNull(result.defaultDepartmentId());
        assertNotNull(result.defaultServicePointId());
        assertNotNull(result.ownerRoleId());
        assertNotNull(result.facilityAdminRoleId());

        TenantContext.setTenantId(result.organizationId());
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            assertEquals(1, jdbc.queryForObject(
                "select count(*) from tenant_memberships where tenant_id=? and id=? and membership_status='ACTIVE'",
                Integer.class, result.organizationId(), result.ownerMembershipId()));
            assertEquals(1, jdbc.queryForObject(
                "select count(*) from membership_role_assignments where tenant_id=? and membership_id=? and role_id=? and revoked_at is null",
                Integer.class, result.organizationId(), result.ownerMembershipId(), result.ownerRoleId()));
            assertEquals(1, jdbc.queryForObject(
                "select count(*) from departments where tenant_id=? and id=?",
                Integer.class, result.organizationId(), result.defaultDepartmentId()));
            assertEquals(1, jdbc.queryForObject(
                "select count(*) from service_points where tenant_id=? and id=?",
                Integer.class, result.organizationId(), result.defaultServicePointId()));
        });

        var extraFacility = administration.createFacility(new OrganizationAdministrationService.FacilityInput(
            "BRANCH-" + UUID.randomUUID().toString().substring(0, 8), "Second Clinic", "CLINIC",
            "Kigali", "Kicukiro", "Kigali City", "+250780000001", "branch@example.test"));
        var department = administration.createDepartment(extraFacility.id(),
            new OrganizationAdministrationService.DepartmentInput("OPD", "Outpatient Department", "CLINICAL"));
        var servicePoint = administration.createServicePoint(extraFacility.id(), department.id(),
            new OrganizationAdministrationService.ServicePointInput("CONSULT", "Consultation Room 1", "CONSULTATION"));

        assertEquals("ACTIVE", extraFacility.status());
        assertEquals("OPD", department.code());
        assertEquals("CONSULT", servicePoint.code());

        var roles = administration.roles(null);
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("ORGANIZATION_OWNER")));
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("FACILITY_ADMIN")));

        var invitation = administration.invite("facility-admin@example.test",
            roles.stream().filter(role -> role.roleKey().equals("FACILITY_ADMIN")).findFirst().orElseThrow().id(),
            extraFacility.id());
        assertNotNull(invitation.id());
        assertEquals("facility-admin@example.test", invitation.email());
    }

    @Test
    void unverifiedOidcEmailCannotProvisionAnOrganization() {
        Jwt jwt = Jwt.withTokenValue("synthetic-unverified-token")
            .header("alg", "none").issuer("https://identity.medhub.test")
            .subject("unverified-" + UUID.randomUUID())
            .claim("email_verified", false).claim("email", "unverified@example.test").build();

        var request = new OrganizationOnboardingService.OnboardingRequest(
            "Invalid Organization Ltd", "Invalid Organization", "RW", null, null,
            null, null, "INVALID", "Invalid Clinic", "CLINIC",
            null, null, null, null, null);

        assertThrows(SecurityException.class, () -> onboarding.onboard(request, jwt));
    }
}
