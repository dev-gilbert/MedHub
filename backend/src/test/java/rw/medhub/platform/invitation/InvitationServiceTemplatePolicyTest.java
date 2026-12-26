package rw.medhub.platform.invitation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class InvitationServiceTemplatePolicyTest {
    @Test void operationalTemplatesRequireOperationalAppointmentAuthority() {
        assertEquals("role.assign.operational_templates",
            InvitationService.templateAppointmentPermission("RECEPTIONIST"));
        assertEquals("role.assign.operational_templates",
            InvitationService.templateAppointmentPermission("CASHIER"));
    }

    @Test void clinicalTemplatesRequireClinicalAppointmentAuthority() {
        assertEquals("role.assign.clinical_templates",
            InvitationService.templateAppointmentPermission("TRIAGE_NURSE"));
        assertEquals("role.assign.clinical_templates",
            InvitationService.templateAppointmentPermission("CLINICIAN"));
    }

    @Test void privilegedTemplatesRequireGovernanceAppointmentAuthority() {
        assertEquals("role.assign.governance",
            InvitationService.templateAppointmentPermission("CLINICAL_GOVERNANCE"));
        assertEquals("role.assign.operational_templates",
            InvitationService.templateAppointmentPermission("FACILITY_ADMIN"));
    }

    @Test void unknownOrOrganizationOwnerTemplatesCannotBeAppointed() {
        assertNull(InvitationService.templateAppointmentPermission("ORGANIZATION_OWNER"));
        assertNull(InvitationService.templateAppointmentPermission("UNKNOWN"));
        assertNull(InvitationService.templateAppointmentPermission(null));
    }
}
