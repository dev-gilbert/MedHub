package rw.medhub.outpatient;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

class OutpatientWorkflowServiceTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final MedHubAuthorization authorization=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final OutpatientWorkflowService service=new OutpatientWorkflowService(jdbc,authorization,audit);

    @AfterEach void clear(){
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test void catalogFailsClosedWithoutTenantContext(){
        assertThrows(IllegalStateException.class,()->service.catalog(UUID.randomUUID()));
        verifyNoInteractions(jdbc,authorization,audit);
    }

    @Test void bookingRequiresFacilityPermissionBeforePatientLookup(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"appointment.manage")).thenReturn(false);
        var request=new OutpatientWorkflowService.AppointmentInput(UUID.randomUUID(),UUID.randomUUID(),
            null,null,null,OffsetDateTime.now().plusDays(1),OffsetDateTime.now().plusDays(1).plusMinutes(15),"review");
        assertThrows(AccessDeniedException.class,()->service.bookAppointment(facility,request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void paymentCaptureRequiresPaymentPermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"payment.collect")).thenReturn(false);
        var request=new OutpatientWorkflowService.PaymentInput(new BigDecimal("10.00"),"RWF","CASH",null,"idempotency-1");
        assertThrows(AccessDeniedException.class,()->service.collectPayment(facility,UUID.randomUUID(),request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void refundCaptureRequiresPaymentReversePermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"payment.reverse")).thenReturn(false);
        var request=new OutpatientWorkflowService.RefundInput(new BigDecimal("5.00"),"RWF","Customer refund",null,"refund-idem-1");
        assertThrows(AccessDeniedException.class,()->service.refundPayment(facility,UUID.randomUUID(),request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void triageEscalationRequiresDedicatedPermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"triage.record")).thenReturn(true);
        when(authorization.hasPermission(facility,"triage.escalate")).thenReturn(false);
        var request=new OutpatientWorkflowService.TriageInput(UUID.randomUUID(),null,null,null,null,null,
            null,null,null,null,null,null,"URGENT","FACILITY_PROTOCOL","1","Reason for escalation",
            null,null);
        assertThrows(AccessDeniedException.class,()->service.recordTriage(facility,request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void triageProtocolDraftRequiresGovernancePermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"triage.protocol.manage")).thenReturn(false);
        var request=new OutpatientWorkflowService.TriageProtocolInput("FACILITY_TRIAGE","1","Facility protocol",
            List.of("RED","GREEN"),java.time.LocalDate.now(),null,"Approved by clinical committee");
        assertThrows(AccessDeniedException.class,()->service.createTriageProtocol(facility,request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void triageProtocolCannotContainDuplicateAcuityCodes(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"triage.protocol.manage")).thenReturn(true);
        var request=new OutpatientWorkflowService.TriageProtocolInput("FACILITY_TRIAGE","1","Facility protocol",
            List.of("RED","red"),java.time.LocalDate.now(),null,"Approved by clinical committee");
        assertThrows(IllegalArgumentException.class,()->service.createTriageProtocol(facility,request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void triageRejectsInconsistentBloodPressureBeforePatientLookup(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"triage.record")).thenReturn(true);
        var request=new OutpatientWorkflowService.TriageInput(UUID.randomUUID(),null,null,null,80,90,
            null,null,null,null,null,null,"URGENT","FACILITY_TRIAGE","1",null,null,null);
        assertThrows(IllegalArgumentException.class,()->service.recordTriage(facility,request));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void orderAuthorizationRequiresActionSpecificPermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"order.authorize")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.transitionOrder(facility,UUID.randomUUID(),
            new OutpatientWorkflowService.OrderTransition("AUTHORIZED",null)));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void encounterClosureRequiresActionSpecificPermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"encounter.close")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.transitionEncounter(facility,UUID.randomUUID(),
            new OutpatientWorkflowService.EncounterTransition("COMPLETED",null)));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void invoiceReconciliationRequiresDedicatedPermission(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"invoice.reconcile")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.reconciliation(facility,
            OffsetDateTime.now().minusDays(1),OffsetDateTime.now()));
        verifyNoInteractions(jdbc,audit);
    }
}
