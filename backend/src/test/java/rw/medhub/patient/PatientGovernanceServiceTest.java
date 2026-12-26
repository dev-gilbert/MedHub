package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.HashMap;
import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

class PatientGovernanceServiceTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final MedHubAuthorization authorization=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final PatientGovernanceService service=new PatientGovernanceService(jdbc,authorization,audit);

    @AfterEach void clear(){
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test void representativeAuthorityRequiresDedicatedPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.representative.manage")).thenReturn(false);
        var request=new PatientGovernanceService.AuthorityInput(UUID.randomUUID(),"LEGAL_GUARDIAN",
            List.of("RECORD_ACCESS"),"synthetic-evidence","DOCUMENT_REVIEW",null,null);
        assertThrows(AccessDeniedException.class,()->service.createAuthority(facility,UUID.randomUUID(),request));
        verifyNoInteractions(jdbc,audit);
    }


    @Test void relationshipCreationRequiresDedicatedGovernancePermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.representative.manage")).thenReturn(false);
        var request=new PatientGovernanceService.RelationshipInput(null,"GUARDIAN","Synthetic guardian",
            "0780000000","CONTACT_ONLY",null,null);
        assertThrows(AccessDeniedException.class,()->service.createRelationship(facility,UUID.randomUUID(),request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void authorityWorklistRequiresGovernancePermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.representative.manage")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.authorities(facility,UUID.randomUUID()));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void relationshipWorklistRequiresPatientReadPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.read")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.relationships(facility,UUID.randomUUID()));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void consentCaptureRequiresDedicatedPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.consent.capture")).thenReturn(false);
        var request=new PatientGovernanceService.ConsentInput("CARE","CARE_DELIVERY","GRANTED","{}",
            "policy-1",null,"IN_PERSON",null,"synthetic-evidence",null,null);
        assertThrows(AccessDeniedException.class,()->service.recordConsent(facility,UUID.randomUUID(),request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void consentHistoryRequiresReadPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.consent.read")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.consentHistory(facility,UUID.randomUUID()));
        verifyNoInteractions(jdbc,audit);
    }
    @Test void effectiveConsentRequiresReadPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.consent.read")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.effectiveConsent(facility,UUID.randomUUID(),"CARE","CARE_DELIVERY"));
        verifyNoInteractions(jdbc,audit);
    }
    @Test void effectiveConsentFailsClosedForMissingExpiredAndConflictingDecisions(){
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), patient=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        when(authorization.hasPermission(facility,"patient.consent.read")).thenReturn(true);
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.eq(Integer.class),
            org.mockito.ArgumentMatchers.eq(tenant),org.mockito.ArgumentMatchers.eq(facility),
            org.mockito.ArgumentMatchers.eq(patient))).thenReturn(1);
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.eq(tenant),
            org.mockito.ArgumentMatchers.eq(facility),org.mockito.ArgumentMatchers.eq(patient),
            org.mockito.ArgumentMatchers.eq("CARE"),org.mockito.ArgumentMatchers.eq("DELIVERY")))
            .thenReturn(List.of())
            .thenReturn(List.of(new HashMap<String,Object>(Map.of("status","GRANTED","expired",true,"same_time_count",1L))))
            .thenReturn(List.of(new HashMap<String,Object>(Map.of("status","GRANTED","expired",false,"same_time_count",2L))))
            .thenReturn(List.of(new HashMap<String,Object>(Map.of("status","WITHDRAWN","expired",false,"same_time_count",1L))));
        assertEquals("NO_DECISION",service.effectiveConsent(facility,patient,"CARE","DELIVERY").get("state"));
        assertEquals("EXPIRED",service.effectiveConsent(facility,patient,"CARE","DELIVERY").get("state"));
        assertEquals("AMBIGUOUS",service.effectiveConsent(facility,patient,"CARE","DELIVERY").get("state"));
        assertEquals("WITHDRAWN",service.effectiveConsent(facility,patient,"CARE","DELIVERY").get("state"));
    }
    @Test void reverificationRequiresDedicatedPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.representative.manage")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.reverifyAuthority(facility,UUID.randomUUID(),
            UUID.randomUUID(),"review evidence",null));
        verifyNoInteractions(jdbc,audit);
    }
}
