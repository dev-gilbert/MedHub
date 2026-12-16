package rw.medhub.platform.organization;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;
import rw.medhub.platform.identity.IdentityOrganizationService;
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
    @Autowired IdentityOrganizationService identityOrganizations;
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
        var discovered = identityOrganizations.listForIdentity(jwt);
        assertEquals(1, discovered.size());
        assertEquals(result.organizationId(), discovered.getFirst().id());
        Jwt unrelatedJwt = Jwt.withTokenValue("synthetic-unrelated-token")
            .header("alg", "none").issuer(issuer).subject("unrelated-" + UUID.randomUUID()).build();
        assertTrue(identityOrganizations.listForIdentity(unrelatedJwt).isEmpty());

        TenantContext.setTenantId(result.organizationId());
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertEquals(1, administration.members(null).size());
        assertThrows(IllegalArgumentException.class,
            () -> administration.membershipStatus(result.ownerMembershipId(), "SUSPENDED"));

        UUID managerUserId = UUID.randomUUID();
        UUID managerRoleId = UUID.randomUUID();
        String managerSubject = "manager-" + UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            jdbc.update("""
                insert into app_users (id, identity_issuer, identity_subject, email, status)
                values (?, ?, ?, ?, 'ACTIVE')
                """, managerUserId, issuer, managerSubject, "manager-" + UUID.randomUUID() + "@example.test");
            jdbc.update("""
                insert into tenant_memberships (tenant_id, user_id, membership_status)
                values (?, ?, 'ACTIVE')
                """, result.organizationId(), managerUserId);
            jdbc.update("""
                insert into tenant_roles (tenant_id, id, role_key, display_name, scope)
                values (?, ?, 'MEMBERSHIP_MANAGER', 'Membership Manager', 'ORGANIZATION')
                """, result.organizationId(), managerRoleId);
            jdbc.update("""
                insert into tenant_role_permissions (tenant_id, role_id, permission_key)
                values (?, ?, 'membership.manage'), (?, ?, 'membership.read')
                """, result.organizationId(), managerRoleId, result.organizationId(), managerRoleId);
            jdbc.update("""
                insert into membership_role_assignments (tenant_id, membership_id, role_id, facility_id)
                select ?, id, ?, null from tenant_memberships where tenant_id = ? and user_id = ?
                """, result.organizationId(), managerRoleId, result.organizationId(), managerUserId);
        });
        UUID managerMembershipId = tx.execute(status -> jdbc.queryForObject("""
            select id from tenant_memberships where tenant_id = ? and user_id = ?
            """, UUID.class, result.organizationId(), managerUserId));
        Jwt managerJwt = Jwt.withTokenValue("synthetic-manager-token")
            .header("alg", "none").issuer(issuer).subject(managerSubject).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(managerJwt));
        assertThrows(IllegalStateException.class,
            () -> administration.membershipStatus(result.ownerMembershipId(), "SUSPENDED"));
        assertThrows(IllegalArgumentException.class,
            () -> administration.membershipStatus(managerMembershipId, "SUSPENDED"));
        assertEquals(2, administration.members(null).size());
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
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
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("RECEPTIONIST")));
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("TRIAGE_NURSE")));
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("CLINICIAN")));
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("CASHIER")));
        assertTrue(roles.stream().anyMatch(role -> role.roleKey().equals("CLINICAL_GOVERNANCE")));

        var clinicianRole=roles.stream().filter(role -> role.roleKey().equals("CLINICIAN")).findFirst().orElseThrow();
        var governanceRole=roles.stream().filter(role -> role.roleKey().equals("CLINICAL_GOVERNANCE")).findFirst().orElseThrow();
        assertNotNull(administration.invite("clinician@example.test",clinicianRole.id(),extraFacility.id()).id());
        assertNotNull(administration.invite("governance@example.test",governanceRole.id(),extraFacility.id()).id());

        var invitation = administration.invite("facility-admin@example.test",
            roles.stream().filter(role -> role.roleKey().equals("FACILITY_ADMIN")).findFirst().orElseThrow().id(),
            extraFacility.id());
        assertNotNull(invitation.id());
        assertEquals("facility-admin@example.test", invitation.email());

        UUID facilityAdminUserId = UUID.randomUUID();
        String facilityAdminSubject = "facility-admin-" + UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            jdbc.update("""
                insert into app_users (id, identity_issuer, identity_subject, email, status)
                values (?, ?, ?, ?, 'ACTIVE')
                """, facilityAdminUserId, issuer, facilityAdminSubject,
                "facility-admin-" + UUID.randomUUID() + "@example.test");
            jdbc.update("""
                insert into tenant_memberships (tenant_id, user_id, membership_status)
                values (?, ?, 'ACTIVE')
                """, result.organizationId(), facilityAdminUserId);
            UUID facilityAdminMembershipId = jdbc.queryForObject("""
                select id from tenant_memberships where tenant_id = ? and user_id = ?
                """, UUID.class, result.organizationId(), facilityAdminUserId);
            jdbc.update("""
                insert into facility_memberships (tenant_id, facility_id, membership_id)
                values (?, ?, ?)
                """, result.organizationId(), extraFacility.id(), facilityAdminMembershipId);
            jdbc.update("""
                insert into membership_role_assignments (tenant_id, membership_id, role_id, facility_id)
                values (?, ?, ?, ?)
                """, result.organizationId(), facilityAdminMembershipId,
                roles.stream().filter(role -> role.roleKey().equals("FACILITY_ADMIN")).findFirst().orElseThrow().id(),
                extraFacility.id());
        });
        Jwt facilityAdminJwt = Jwt.withTokenValue("synthetic-facility-admin-token")
            .header("alg", "none").issuer(issuer).subject(facilityAdminSubject).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(facilityAdminJwt));
        var receptionistRole=administration.roles(extraFacility.id()).stream()
            .filter(role -> role.roleKey().equals("RECEPTIONIST")).findFirst().orElseThrow();
        var cashierRole=administration.roles(extraFacility.id()).stream()
            .filter(role -> role.roleKey().equals("CASHIER")).findFirst().orElseThrow();
        assertNotNull(administration.invite("reception@example.test",receptionistRole.id(),extraFacility.id()).id());
        assertNotNull(administration.invite("cashier@example.test",cashierRole.id(),extraFacility.id()).id());
        assertThrows(SecurityException.class,()->administration.invite("clinician-denied@example.test",
            clinicianRole.id(),extraFacility.id()));
        assertThrows(SecurityException.class,()->administration.invite("governance-denied@example.test",
            governanceRole.id(),extraFacility.id()));
        assertEquals(result.organizationId(), administration.profile(extraFacility.id()).id());
        assertEquals(1, administration.facilities().size());
        assertEquals(extraFacility.id(), administration.facilities().getFirst().id());
        assertTrue(administration.roles(extraFacility.id()).stream()
            .allMatch(role -> role.scope().equals("FACILITY")));
        assertEquals(3, administration.members(extraFacility.id()).size());
        assertFalse(administration.members(extraFacility.id()).getFirst().canManageMemberships());
        assertThrows(SecurityException.class, () -> administration.departments(result.facilityId()));
        assertThrows(SecurityException.class,
            () -> administration.membershipStatus(result.ownerMembershipId(), "SUSPENDED"));
        assertThrows(SecurityException.class, () -> administration.createFacility(
            new OrganizationAdministrationService.FacilityInput("DENIED", "Denied Branch", "CLINIC",
                null, null, null, null, null)));
        var scopedInvitation = administration.invite("another-admin@example.test",
            administration.roles(extraFacility.id()).stream()
                .filter(role -> role.roleKey().equals("FACILITY_ADMIN")).findFirst().orElseThrow().id(),
            extraFacility.id());
        administration.revokeInvitation(scopedInvitation.id());
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

        administration.facilityStatus(extraFacility.id(), "INACTIVE");
        assertThrows(SecurityException.class, () -> administration.departments(extraFacility.id()));
        assertThrows(IllegalStateException.class,
            () -> administration.facilityStatus(result.facilityId(), "INACTIVE"));
        administration.facilityStatus(extraFacility.id(), "ACTIVE");
        assertEquals(1, administration.departments(extraFacility.id()).size());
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
