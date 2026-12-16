package rw.medhub.patient;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import java.util.UUID;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

class PatientDuplicateMergeServiceAuthorizationTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final MedHubAuthorization authorization=mock(MedHubAuthorization.class);
    private final AuditEventService audit=mock(AuditEventService.class);
    private final PatientDuplicateMergeService service=new PatientDuplicateMergeService(jdbc,authorization,audit);

    @AfterEach void clear(){TenantContext.clear();}

    @Test void duplicateReviewWorklistRequiresReviewPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.duplicate.review")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.duplicateReviews(facility));
        verifyNoInteractions(jdbc,audit);
    }

    @Test void mergeRequestWorklistRequiresIndependentApprovalPermissionBeforeDatabaseAccess(){
        UUID facility=UUID.randomUUID();
        TenantContext.setTenantId(UUID.randomUUID());
        when(authorization.hasPermission(facility,"patient.duplicate.merge.approve")).thenReturn(false);
        assertThrows(AccessDeniedException.class,()->service.mergeRequests(facility));
        verifyNoInteractions(jdbc,audit);
    }
}
