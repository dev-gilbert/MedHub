package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;

@SpringBootTest
class RepresentativeReverificationIntegrationTest {
    @Autowired PatientGovernanceService governance;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean MedHubAuthorization authorization;

    private record Fixture(UUID tenant, UUID facility, UUID firstVerifier, UUID secondVerifier, UUID captureActor,
                           UUID patient, UUID relationship, UUID oldAuthority) {}

    @AfterEach void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(UUID user) {
        Jwt jwt=Jwt.withTokenValue("synthetic-reverification-token").header("alg","none")
            .issuer("https://medhub.test").subject(user.toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private Fixture fixture() {
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), first=UUID.randomUUID(),
            second=UUID.randomUUID(), capture=UUID.randomUUID(), patient=UUID.randomUUID(), relationship=UUID.randomUUID(),
            authority=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                tenant,"Synthetic representative verification","Synthetic representative verification");
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Synthetic clinic','CLINIC')",
                facility,tenant,"RV-"+tenant.toString().substring(0,8));
            db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://medhub.test',?,'ACTIVE')",
                first,first.toString());
            db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://medhub.test',?,'ACTIVE')",
                second,second.toString());
            db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://medhub.test',?,'ACTIVE')",
                capture,capture.toString());
            db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE'),(?,?,'ACTIVE'),(?,?,'ACTIVE')",
                tenant,first,tenant,second,tenant,capture);
            db.update("""
                insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by)
                values(?,?,?,?,'Synthetic','Patient',?)
                """,patient,tenant,facility,"RV-"+patient.toString().substring(0,12),first);
            db.update("""
                insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
                values(?,?,?,?,'Synthetic verification fixture')
                """,tenant,facility,patient,first);
            db.update("""
                insert into patient_relationships(id,tenant_id,facility_id,patient_id,relationship_type,
                    contact_name,authorization_scope)
                values(?,?,?,?,'GUARDIAN','Synthetic representative','RECORD_ACCESS')
                """,relationship,tenant,facility,patient);
            db.update("""
                insert into patient_representative_authorities(id,tenant_id,facility_id,patient_id,relationship_id,
                    authority_type,scopes,verification_method,verified_by,verified_at,valid_from,valid_until)
                values(?,?,?,?,?,'LEGAL_GUARDIAN',ARRAY['CONSENT_DECISION']::text[],'DOCUMENT_REVIEW',
                    ?,now(),now()-interval '4 days',now()+interval '30 days')
                """,authority,tenant,facility,patient,relationship,first);
            db.update("""
                insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,
                    status,policy_version,captured_by,capture_method,representative_authority_id,scope,effective_at)
                values(?,?,?,'RESEARCH','OPTIONAL_CONTACT','GRANTED','v1',?,'AUTHORIZED_PROXY',?,'{"channel":"email"}'::jsonb,now()-interval '3 days')
                """,tenant,facility,patient,first,authority);
        });
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        return new Fixture(tenant,facility,first,second,capture,patient,relationship,authority);
    }

    @Test void reverificationReplacesAuthorityAndDoesNotTransferPriorProxyConsent() {
        Fixture f=fixture();
        authenticate(f.secondVerifier());
        var input=new PatientGovernanceService.AuthorityInput(
            f.relationship(),"LEGAL_GUARDIAN",List.of("CONSENT_DECISION"),
            "SYNTHETIC-EVIDENCE-RECHECK","DOCUMENT_REVIEW",
            OffsetDateTime.now().minusMinutes(1),OffsetDateTime.now().plusDays(30));

        UUID replacement=governance.reverifyAuthority(f.facility(),f.patient(),f.oldAuthority(),
            "Synthetic periodic authority review",input);

        TenantContext.setTenantId(f.tenant());
        Map<String,Object> old=new TransactionTemplate(transactions).execute(tx -> db.queryForMap("""
            select revoked_at,revocation_reason from patient_representative_authorities
             where tenant_id=? and facility_id=? and patient_id=? and id=?
            """,f.tenant(),f.facility(),f.patient(),f.oldAuthority()));
        Map<String,Object> current=new TransactionTemplate(transactions).execute(tx -> db.queryForMap("""
            select relationship_id,verified_by,revoked_at from patient_representative_authorities
             where tenant_id=? and facility_id=? and patient_id=? and id=?
            """,f.tenant(),f.facility(),f.patient(),replacement));

        assertNotNull(old.get("revoked_at"));
        assertTrue(String.valueOf(old.get("revocation_reason")).contains("Synthetic periodic authority review"));
        assertEquals(f.relationship(),current.get("relationship_id"));
        assertEquals(f.secondVerifier(),current.get("verified_by"));
        assertNull(current.get("revoked_at"));
        assertEquals("AUTHORITY_INVALID",
            governance.effectiveConsent(f.facility(),f.patient(),"RESEARCH","OPTIONAL_CONTACT").get("state"));

        authenticate(f.captureActor());
        var freshProxyConsent=new PatientGovernanceService.ConsentInput(
            "RESEARCH","OPTIONAL_CONTACT","GRANTED","{\"channel\":\"email\"}","v1",null,
            "AUTHORIZED_PROXY",replacement,"SYNTHETIC-NEW-CONSENT",OffsetDateTime.now(),null);
        assertNotNull(governance.recordConsent(f.facility(),f.patient(),freshProxyConsent));
        var revokedProxyConsent=new PatientGovernanceService.ConsentInput(
            "RESEARCH","OPTIONAL_CONTACT","GRANTED","{\"channel\":\"email\"}","v1",null,
            "AUTHORIZED_PROXY",f.oldAuthority(),"SYNTHETIC-OLD-CONSENT",OffsetDateTime.now(),null);
        assertThrows(AccessDeniedException.class,
            () -> governance.recordConsent(f.facility(),f.patient(),revokedProxyConsent));
        assertEquals("GRANTED",
            governance.effectiveConsent(f.facility(),f.patient(),"RESEARCH","OPTIONAL_CONTACT").get("state"));

        authenticate(f.secondVerifier());
        assertThrows(AccessDeniedException.class,() -> governance.reverifyAuthority(
            f.facility(),f.patient(),replacement,"Same verifier cannot re-verify itself",input));
    }

    @Test void expiredRepresentativeAuthorityInvalidatesHistoricalProxyConsent() {
        Fixture f=fixture();
        UUID expiredRelationship=UUID.randomUUID(),expiredAuthority=UUID.randomUUID();
        TenantContext.setTenantId(f.tenant());
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            db.update("""
                insert into patient_relationships(id,tenant_id,facility_id,patient_id,relationship_type,
                    contact_name,authorization_scope)
                values(?,?,?,?,'GUARDIAN','Expired synthetic representative','RECORD_ACCESS')
                """,expiredRelationship,f.tenant(),f.facility(),f.patient());
            db.update("""
                insert into patient_representative_authorities(id,tenant_id,facility_id,patient_id,relationship_id,
                    authority_type,scopes,verification_method,verified_by,verified_at,valid_from,valid_until)
                values(?,?,?,?,?,'LEGAL_GUARDIAN',ARRAY['CONSENT_DECISION']::text[],'DOCUMENT_REVIEW',
                    ?,now()-interval '3 days',now()-interval '30 days',now()-interval '1 day')
                """,expiredAuthority,f.tenant(),f.facility(),f.patient(),expiredRelationship,f.firstVerifier());
            db.update("""
                insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,
                    status,policy_version,captured_by,capture_method,representative_authority_id,scope,effective_at)
                values(?,?,?,'RESEARCH','OPTIONAL_CONTACT','GRANTED','v1',?,
                    'AUTHORIZED_PROXY',?,'{"dataset":"PATIENT_DIRECTORY","columns":["MRN"]}'::jsonb,
                    now()-interval '2 days')
                """,f.tenant(),f.facility(),f.patient(),f.firstVerifier(),expiredAuthority);
        });
        TenantContext.setTenantId(f.tenant());
        authenticate(f.captureActor());
        assertEquals("AUTHORITY_INVALID",governance.effectiveConsent(
            f.facility(),f.patient(),"RESEARCH","OPTIONAL_CONTACT").get("state"));
        assertThrows(AccessDeniedException.class,()->new TransactionTemplate(transactions).executeWithoutResult(tx->
            governance.requireProcessingConsent(f.facility(),f.patient(),"RESEARCH","OPTIONAL_CONTACT",
                "v1","{\"dataset\":\"PATIENT_DIRECTORY\",\"columns\":[\"MRN\"]}")));
    }

}
