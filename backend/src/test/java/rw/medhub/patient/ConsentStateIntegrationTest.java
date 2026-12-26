package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import java.util.UUID;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class ConsentStateIntegrationTest {
    @Autowired PatientGovernanceService governance;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean MedHubAuthorization authorization;

    @AfterEach void clear() { TenantContext.clear(); }

    @Test void proxyGrantStopsAuthorizingWhenAuthorityIsRevoked() {
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), actor=UUID.randomUUID(),
            patient=UUID.randomUUID(), relationship=UUID.randomUUID(), authority=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        TransactionTemplate tx=new TransactionTemplate(transactions);
        tx.executeWithoutResult(s->{
            jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",tenant,"Proxy test","Proxy test");
            jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Proxy test','CLINIC')",facility,tenant,"PT-"+tenant.toString().substring(0,8));
            jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://consent.test',?,'ACTIVE')",actor,actor.toString());
            jdbc.update("""
                insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by,country_code,preferred_language)
                values(?,?,?,?,'Synthetic','Patient',?,'RW','en')
                """,patient,tenant,facility,"P-"+patient,actor);
            jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'TEST')",tenant,facility,patient,actor);
            jdbc.update("""
                insert into patient_relationships(id,tenant_id,facility_id,patient_id,relationship_type,contact_name,authorization_scope)
                values(?,?,?,?,'GUARDIAN','Synthetic representative','RECORD_ACCESS')
                """,relationship,tenant,facility,patient);
            jdbc.update("""
                insert into patient_representative_authorities(id,tenant_id,facility_id,patient_id,relationship_id,authority_type,scopes,verification_method,verified_by)
                values(?,?,?,?,?,'LEGAL_GUARDIAN',ARRAY['CONSENT_DECISION'],'DOCUMENT_REVIEW',?)
                """,authority,tenant,facility,patient,relationship,actor);
            jdbc.update("""
                insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,status,policy_version,captured_by,capture_method,representative_authority_id,scope)
                values(?,?,?,'TEST','PROXY','GRANTED','v1',?,'AUTHORIZED_PROXY',?,'{"channel":"research"}'::jsonb)
                """,tenant,facility,patient,actor,authority);
        });
        assertEquals("GRANTED",governance.effectiveConsent(facility,patient,"TEST","PROXY").get("state"));
        tx.executeWithoutResult(s->governance.requireProcessingConsent(facility,patient,"TEST","PROXY","v1","{\"channel\":\"research\"}"));
        assertThrows(AccessDeniedException.class,()->tx.executeWithoutResult(s->
            governance.requireProcessingConsent(facility,patient,"TEST","PROXY","v2","{\"channel\":\"research\"}")));
        assertThrows(AccessDeniedException.class,()->tx.executeWithoutResult(s->
            governance.requireProcessingConsent(facility,patient,"TEST","PROXY","v1","{\"channel\":\"other\"}")));
        tx.executeWithoutResult(s->jdbc.update("""
            update patient_representative_authorities set revoked_by=?,revoked_at=now(),revocation_reason='Synthetic revocation'
            where tenant_id=? and id=?
            """,actor,tenant,authority));
        assertEquals("AUTHORITY_INVALID",governance.effectiveConsent(facility,patient,"TEST","PROXY").get("state"));
        assertThrows(AccessDeniedException.class,()->tx.executeWithoutResult(t->
            governance.requireProcessingConsent(facility,patient,"TEST","PROXY","v1","{\"channel\":\"research\"}")));
    }

    @Test void effectiveStateIsPurposeScopedAndFailsClosedOnExpiryAndConflicts() {
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), otherFacility=UUID.randomUUID(), actor=UUID.randomUUID(), patient=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        TransactionTemplate tx=new TransactionTemplate(transactions);
        tx.executeWithoutResult(s->{
            jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",tenant,"Consent test","Consent test");
            jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Consent test','CLINIC')",facility,tenant,"CT-"+tenant.toString().substring(0,8));
            jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Other consent facility','CLINIC')",otherFacility,tenant,"OT-"+tenant.toString().substring(0,8));
            jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://consent.test',?,'ACTIVE')",actor,actor.toString());
            jdbc.update("""
                insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by,country_code,preferred_language)
                values(?,?,?,?,'Synthetic','Patient',?,'RW','en')
                """,patient,tenant,facility,"C-"+patient,actor);
            jdbc.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason) values(?,?,?,?,'TEST')",tenant,facility,patient,actor);
            jdbc.update("""
                insert into patient_consent_events(tenant_id,facility_id,patient_id,consent_type,purpose_code,status,policy_version,captured_by,capture_method,effective_at,expires_at)
                values(?,?,?,'TEST','EXPIRED','GRANTED','v1',?,'IN_PERSON',now()-interval '2 days',now()-interval '1 day'),
                      (?,?,?,'TEST','FUTURE','GRANTED','v1',?,'IN_PERSON',now()+interval '1 day',null),
                      (?,?,?,'TEST','WITHDRAWN','GRANTED','v1',?,'IN_PERSON',now()-interval '2 days',null),
                      (?,?,?,'TEST','WITHDRAWN','WITHDRAWN','v1',?,'IN_PERSON',now()-interval '1 day',null),
                      (?,?,?,'TEST','CONFLICT','GRANTED','v1',?,'IN_PERSON',now()-interval '1 day',null),
                      (?,?,?,'TEST','CONFLICT','REFUSED','v1',?,'IN_PERSON',now()-interval '1 day',null)
                """,tenant,facility,patient,actor,tenant,facility,patient,actor,tenant,facility,patient,actor,
                tenant,facility,patient,actor,tenant,facility,patient,actor,tenant,facility,patient,actor);
        });
        assertEquals("EXPIRED",governance.effectiveConsent(facility,patient,"TEST","EXPIRED").get("state"));
        assertEquals("NO_DECISION",governance.effectiveConsent(facility,patient,"TEST","FUTURE").get("state"));
        assertEquals("WITHDRAWN",governance.effectiveConsent(facility,patient,"TEST","WITHDRAWN").get("state"));
        assertEquals("AMBIGUOUS",governance.effectiveConsent(facility,patient,"TEST","CONFLICT").get("state"));
        assertEquals("NO_DECISION",governance.effectiveConsent(facility,patient,"OTHER","WITHDRAWN").get("state"));
        assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->governance.effectiveConsent(otherFacility,patient,"TEST","WITHDRAWN"));
        when(authorization.hasPermission(facility,"patient.consent.read")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->governance.effectiveConsent(facility,patient,"TEST","EXPIRED"));
    }
}
