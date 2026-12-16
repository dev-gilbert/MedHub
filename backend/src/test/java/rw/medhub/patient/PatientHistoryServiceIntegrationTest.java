package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;

import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class PatientHistoryServiceIntegrationTest {
    @Autowired PatientHistoryService history;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean MedHubAuthorization authorization;

    @AfterEach void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test void survivorReadsRecursiveSourceFinancialAndClinicalHistoryWithoutRewritingSourceRecords() {
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), actor=UUID.randomUUID();
        UUID survivor=UUID.randomUUID(), intermediate=UUID.randomUUID(), oldest=UUID.randomUUID();
        UUID unrelated=UUID.randomUUID(), invoice=UUID.randomUUID(), encounter=UUID.randomUUID();
        UUID firstReview=UUID.randomUUID(), secondReview=UUID.randomUUID();
        UUID firstMerge=UUID.randomUUID(), secondMerge=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                tenant,"Patient history integration","Patient history integration");
            jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Patient history integration','CLINIC')",
                facility,tenant,"PHI-"+tenant.toString().substring(0,8));
            jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://patient-history.test',?,'ACTIVE')",
                actor,"history-actor-"+actor);
            jdbc.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,actor);

            // Seed all identities and their historical rows while each identity is still active.
            insertPatient(tenant,facility,actor,survivor,"SURVIVOR-"+survivor,"ACTIVE",null);
            insertPatient(tenant,facility,actor,intermediate,"INTERMEDIATE-"+intermediate,"ACTIVE",null);
            insertPatient(tenant,facility,actor,oldest,"OLDEST-"+oldest,"ACTIVE",null);
            insertPatient(tenant,facility,actor,unrelated,"UNRELATED-"+unrelated,"ACTIVE",null);

            for (UUID patient : java.util.List.of(survivor,intermediate,oldest)) {
                jdbc.update("""
                  insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
                  values(?,?,?,?,'REGISTRATION')
                  """,tenant,facility,patient,actor);
            }

            jdbc.update("""
              insert into invoices(id,tenant_id,facility_id,patient_id,invoice_number,status,billing_policy,
                currency,subtotal,tax_total,total,amount_paid,issued_at,created_by)
              values(?,?,?,?,?,'DRAFT','POSTPAID','RWF',12000,0,12000,0,null,?)
              """,invoice,tenant,facility,oldest,"HIST-"+invoice,actor);
            jdbc.update("""
              insert into invoice_lines(tenant_id,invoice_id,description,quantity,unit_price,line_total)
              values(?,?,'Historical consultation',1,12000,12000)
              """,tenant,invoice);
            jdbc.update("""
              update invoices set status='ISSUED',issued_at=now()
               where tenant_id=? and facility_id=? and id=?
              """,tenant,facility,invoice);

            jdbc.update("""
              insert into encounters(id,tenant_id,facility_id,patient_id,encounter_number,encounter_type,
                status,started_at,created_by)
              values(?,?,?,?,'ENC-HISTORY','OUTPATIENT','OPEN',now(),?)
              """,encounter,tenant,facility,oldest,actor);
            jdbc.update("""
              insert into encounter_notes(tenant_id,facility_id,encounter_id,note_type,version_number,
                status,content,created_by)
              values(?,?,?,'HISTORY',1,'DRAFT','Synthetic historical note',?)
              """,tenant,facility,encounter,actor);

            // Reproduce two historical merge generations; access rows remain for FK/audit provenance.
            jdbc.update("""
              update patient_facility_access set access_status='REVOKED',revoked_by=?,revoked_at=now()
               where tenant_id=? and facility_id=? and patient_id in (?,?)
              """,actor,tenant,facility,intermediate,oldest);
            jdbc.update("""
              insert into patient_duplicate_reviews(id,tenant_id,facility_id,candidate_patient_id,
                possible_match_patient_id,review_reason)
              values(?,?,?,?,?,'Synthetic earlier duplicate review')
              """,firstReview,tenant,facility,oldest,intermediate);
            jdbc.update("""
              insert into patient_duplicate_reviews(id,tenant_id,facility_id,candidate_patient_id,
                possible_match_patient_id,review_reason)
              values(?,?,?,?,?,'Synthetic later duplicate review')
              """,secondReview,tenant,facility,intermediate,survivor);
            jdbc.update("""
              insert into patient_merge_requests(id,tenant_id,facility_id,duplicate_review_id,
                surviving_patient_id,merged_patient_id,proposed_by,proposal_reason)
              values(?,?,?,?,?,?,?,'Synthetic earlier merge request')
              """,firstMerge,tenant,facility,firstReview,intermediate,oldest,actor);
            jdbc.update("""
              insert into patient_merge_requests(id,tenant_id,facility_id,duplicate_review_id,
                surviving_patient_id,merged_patient_id,proposed_by,proposal_reason)
              values(?,?,?,?,?,?,?,'Synthetic later merge request')
              """,secondMerge,tenant,facility,secondReview,survivor,intermediate,actor);
            jdbc.update("""
              insert into patient_merge_record_provenance(tenant_id,facility_id,merge_request_id,
                resource_type,resource_id,original_patient_id,surviving_patient_id,captured_at)
              values(?,?,?,'ENCOUNTER',?,?,?,now()-interval '1 minute')
              """,tenant,facility,firstMerge,encounter,oldest,intermediate);
            jdbc.update("""
              update encounters set patient_id=? where tenant_id=? and facility_id=? and id=?
              """,intermediate,tenant,facility,encounter);
            jdbc.update("""
              insert into patient_merge_record_provenance(tenant_id,facility_id,merge_request_id,
                resource_type,resource_id,original_patient_id,surviving_patient_id,captured_at)
              values(?,?,?,'ENCOUNTER',?,?,?,now())
              """,tenant,facility,secondMerge,encounter,intermediate,survivor);
            jdbc.update("""
              update encounters set patient_id=? where tenant_id=? and facility_id=? and id=?
              """,survivor,tenant,facility,encounter);
            jdbc.update("""
              update patient_records set record_status='MERGED',merged_into_patient_id=?,updated_at=now()
               where tenant_id=? and id=?
              """,survivor,tenant,intermediate);
            jdbc.update("""
              update patient_records set record_status='MERGED',merged_into_patient_id=?,updated_at=now()
               where tenant_id=? and id=?
              """,intermediate,tenant,oldest);
            jdbc.update("""
              insert into patient_merge_history(tenant_id,facility_id,surviving_patient_id,merged_patient_id,
                reason,approved_by,executed_by,provenance)
              values(?,?,?,?,'Synthetic verified duplicate',?,?, '{}'::jsonb)
              """,tenant,facility,survivor,intermediate,actor,actor);
            jdbc.update("""
              insert into patient_merge_history(tenant_id,facility_id,surviving_patient_id,merged_patient_id,
                reason,approved_by,executed_by,provenance)
              values(?,?,?,?,'Synthetic earlier duplicate',?,?, '{}'::jsonb)
              """,tenant,facility,intermediate,oldest,actor,actor);
        });

        authenticate(actor);
        var financial=history.financialHistory(facility,survivor);
        var clinical=history.clinicalHistory(facility,survivor);

        assertEquals(3,financial.includedPatientIdentities().size());
        assertEquals(2,financial.mergeHistory().size());
        assertEquals(1,financial.invoices().size());
        assertEquals(oldest,financial.invoices().get(0).get("source_patient_id"));
        assertEquals("HIST-"+invoice,financial.invoices().get(0).get("invoice_number"));
        assertEquals(1,financial.invoiceLines().size());
        assertEquals(3,clinical.includedPatientIdentities().size());
        assertEquals(2,clinical.mergeHistory().size());
        assertEquals(2,clinical.recordProvenance().size());
        assertEquals(1,clinical.encounters().size());
        assertEquals(oldest,clinical.encounters().get(0).get("source_patient_id"));
        assertEquals(1,clinical.clinicalNotes().size());

        assertThrows(IllegalArgumentException.class, () -> history.financialHistory(facility,unrelated));
        tx.executeWithoutResult(status -> {
            assertEquals(oldest,jdbc.queryForObject(
                "select patient_id from invoices where tenant_id=? and id=?",UUID.class,tenant,invoice));
            assertEquals("MERGED",jdbc.queryForObject(
                "select record_status from patient_records where tenant_id=? and id=?",String.class,tenant,oldest));
            assertEquals(2,jdbc.queryForObject(
                "select count(*) from audit_events where tenant_id=? and action in ('patient.history.financial.read','patient.history.clinical.read')",
                Integer.class,tenant));
        });
    }

    @Test void triageHistoryLinksOnlyUnambiguousVisitsToTheirEncounter() {
        when(authorization.hasPermission(any(),anyString())).thenReturn(true);
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), actor=UUID.randomUUID(), patient=UUID.randomUUID();
        UUID department=UUID.randomUUID(), servicePoint=UUID.randomUUID();
        UUID linkedQueue=UUID.randomUUID(), ambiguousQueue=UUID.randomUUID(), appointment=UUID.randomUUID();
        UUID linkedTriage=UUID.randomUUID(), unlinkedTriage=UUID.randomUUID(), ambiguousTriage=UUID.randomUUID();
        UUID appointmentTriage=UUID.randomUUID();
        UUID linkedEncounter=UUID.randomUUID(), ambiguousEncounterA=UUID.randomUUID(), ambiguousEncounterB=UUID.randomUUID();
        UUID appointmentEncounter=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        TransactionTemplate tx=new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            jdbc.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                tenant,"Triage linkage integration","Triage linkage integration");
            jdbc.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Triage linkage integration','CLINIC')",
                facility,tenant,"TRIAGE-"+tenant.toString().substring(0,8));
            jdbc.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://patient-history.test',?,'ACTIVE')",
                actor,"triage-link-actor-"+actor);
            jdbc.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,actor);
            insertPatient(tenant,facility,actor,patient,"TRIAGE-"+patient,"ACTIVE",null);
            jdbc.update("""
              insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
              values(?,?,?,?,'REGISTRATION')
              """,tenant,facility,patient,actor);
            jdbc.update("""
              insert into departments(id,tenant_id,facility_id,code,name,department_type)
              values(?,?,?,'TRIAGE','Triage','CLINICAL')
              """,department,tenant,facility);
            jdbc.update("""
              insert into service_points(id,tenant_id,facility_id,department_id,code,name,service_point_type)
              values(?,?,?,?,'TRIAGE','Triage','TRIAGE')
              """,servicePoint,tenant,facility,department);
            jdbc.update("""
              insert into queue_tickets(id,tenant_id,facility_id,patient_id,service_point_id,ticket_number,status,created_by)
              values(?,?,?,?,?,?,'IN_SERVICE',?)
              """,linkedQueue,tenant,facility,patient,servicePoint,"Q-LINKED-"+linkedQueue,actor);
            jdbc.update("""
              insert into queue_tickets(id,tenant_id,facility_id,patient_id,service_point_id,ticket_number,status,created_by)
              values(?,?,?,?,?,?,'IN_SERVICE',?)
              """,ambiguousQueue,tenant,facility,patient,servicePoint,"Q-AMBIG-"+ambiguousQueue,actor);
            jdbc.update("""
              insert into triage_observations(id,tenant_id,facility_id,patient_id,queue_ticket_id,recorded_by,acuity_code,observed_at)
              values(?,?,?,?,?,?,?,now()-interval '1 minute')
              """,linkedTriage,tenant,facility,patient,linkedQueue,actor,"ROUTINE");
            jdbc.update("""
              insert into triage_observations(id,tenant_id,facility_id,patient_id,recorded_by,acuity_code,observed_at)
              values(?,?,?,?,?, ?,now()-interval '2 minutes')
              """,unlinkedTriage,tenant,facility,patient,actor,"ROUTINE");
            jdbc.update("""
              insert into triage_observations(id,tenant_id,facility_id,patient_id,queue_ticket_id,recorded_by,acuity_code,observed_at)
              values(?,?,?,?,?,?,?,now()-interval '3 minutes')
              """,ambiguousTriage,tenant,facility,patient,ambiguousQueue,actor,"ROUTINE");
            jdbc.update("""
              insert into appointments(id,tenant_id,facility_id,patient_id,department_id,service_point_id,
                appointment_number,appointment_type,status,starts_at,ends_at,created_by)
              values(?,?,?,?,?,?,'APT-TRIAGE-LINK','WALK_IN','IN_SERVICE',now(),now()+interval '15 minutes',?)
              """,appointment,tenant,facility,patient,department,servicePoint,actor);
            jdbc.update("""
              insert into triage_observations(id,tenant_id,facility_id,patient_id,appointment_id,recorded_by,acuity_code,observed_at)
              values(?,?,?,?,?,?,?,now()-interval '4 minutes')
              """,appointmentTriage,tenant,facility,patient,appointment,actor,"ROUTINE");
            jdbc.update("""
              insert into encounters(id,tenant_id,facility_id,patient_id,appointment_id,encounter_number,encounter_type,status,created_by)
              values(?,?,?,?,?,'ENC-APPOINTMENT','OUTPATIENT','OPEN',?)
              """,appointmentEncounter,tenant,facility,patient,appointment,actor);
            jdbc.update("""
              insert into encounters(id,tenant_id,facility_id,patient_id,queue_ticket_id,encounter_number,encounter_type,status,created_by)
              values(?,?,?,?,?,'ENC-LINKED','OUTPATIENT','OPEN',?)
              """,linkedEncounter,tenant,facility,patient,linkedQueue,actor);
            jdbc.update("""
              insert into encounters(id,tenant_id,facility_id,patient_id,queue_ticket_id,encounter_number,encounter_type,status,created_by)
              values(?,?,?,?,?,'ENC-AMBIG-A','OUTPATIENT','OPEN',?)
              """,ambiguousEncounterA,tenant,facility,patient,ambiguousQueue,actor);
            jdbc.update("""
              insert into encounters(id,tenant_id,facility_id,patient_id,queue_ticket_id,encounter_number,encounter_type,status,created_by)
              values(?,?,?,?,?,'ENC-AMBIG-B','OUTPATIENT','OPEN',?)
              """,ambiguousEncounterB,tenant,facility,patient,ambiguousQueue,actor);
        });

        authenticate(actor);
        var clinical=history.clinicalHistory(facility,patient);
        var linked=clinical.triageObservations().stream()
            .filter(row -> linkedTriage.equals(row.get("id"))).findFirst().orElseThrow();
        var unlinked=clinical.triageObservations().stream()
            .filter(row -> unlinkedTriage.equals(row.get("id"))).findFirst().orElseThrow();
        var ambiguous=clinical.triageObservations().stream()
            .filter(row -> ambiguousTriage.equals(row.get("id"))).findFirst().orElseThrow();
        var appointmentLinked=clinical.triageObservations().stream()
            .filter(row -> appointmentTriage.equals(row.get("id"))).findFirst().orElseThrow();


        assertEquals(linkedEncounter,linked.get("encounter_id"));
        assertEquals("ENC-LINKED",linked.get("encounter_number"));
        assertEquals("LINKED",linked.get("encounter_link_status"));
        assertEquals(appointmentEncounter,appointmentLinked.get("encounter_id"));
        assertEquals("ENC-APPOINTMENT",appointmentLinked.get("encounter_number"));
        assertEquals("LINKED",appointmentLinked.get("encounter_link_status"));
        assertNull(unlinked.get("encounter_id"));
        assertEquals("UNLINKED",unlinked.get("encounter_link_status"));
        assertNull(ambiguous.get("encounter_id"));
        assertNull(ambiguous.get("encounter_number"));
        assertEquals("AMBIGUOUS",ambiguous.get("encounter_link_status"));
    }

    private void insertPatient(UUID tenant,UUID facility,UUID actor,UUID id,String mrn,String state,UUID mergedInto) {
        jdbc.update("""
          insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,
            created_by,country_code,preferred_language,record_status,merged_into_patient_id)
          values(?,?,?,?,'Synthetic','Patient',?,'RW','en',?,?)
          """,id,tenant,facility,mrn,actor,state,mergedInto);
    }

    private void authenticate(UUID actor) {
        String subject=jdbc.queryForObject("select identity_subject from app_users where id=?",String.class,actor);
        Jwt jwt=Jwt.withTokenValue("synthetic-"+actor).header("alg","none")
            .issuer("https://patient-history.test").subject(subject)
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }
}
