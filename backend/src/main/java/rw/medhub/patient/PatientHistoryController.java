package rw.medhub.patient;

import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/patients/{patientId}/history")
public class PatientHistoryController {
    private final PatientHistoryService history;

    public PatientHistoryController(PatientHistoryService history) {
        this.history = history;
    }

    @GetMapping("/financial")
    public PatientHistoryService.FinancialHistory financial(
            @PathVariable UUID facilityId, @PathVariable UUID patientId) {
        return history.financialHistory(facilityId, patientId);
    }

    @GetMapping("/clinical")
    public PatientHistoryService.ClinicalHistory clinical(
            @PathVariable UUID facilityId, @PathVariable UUID patientId) {
        return history.clinicalHistory(facilityId, patientId);
    }
}
