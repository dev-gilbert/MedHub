package rw.medhub.laboratory;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/laboratory")
public class LaboratoryCriticalEscalationController {
    private final LaboratoryCriticalEscalationService service;
    public LaboratoryCriticalEscalationController(LaboratoryCriticalEscalationService service) {
        this.service=service;
    }

    @PostMapping("/critical-escalation/policies") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createPolicy(@PathVariable UUID facilityId,@Valid @RequestBody PolicyRequest request) {
        return Map.of("id",service.createPolicy(facilityId,request.responseWindowMinutes(),
            request.repeatIntervalMinutes(),request.maxLevels()));
    }

    @PostMapping("/critical-escalation/policies/{policyId}/recipients") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> addRecipient(@PathVariable UUID facilityId,@PathVariable UUID policyId,
        @Valid @RequestBody RecipientRequest request) {
        return Map.of("id",service.addRecipient(facilityId,policyId,request.level(),request.userId()));
    }

    @PostMapping("/critical-escalation/policies/{policyId}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approvePolicy(@PathVariable UUID facilityId,@PathVariable UUID policyId,
        @Valid @RequestBody ApprovalRequest request) {
        service.approvePolicy(facilityId,policyId,request.note());
    }

    @GetMapping("/critical-escalations")
    public List<Map<String,Object>> inbox(@PathVariable UUID facilityId) {
        return service.inbox(facilityId);
    }

    @PostMapping("/critical-escalations/{eventId}/acknowledge") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledge(@PathVariable UUID facilityId,@PathVariable UUID eventId,
        @Valid @RequestBody ApprovalRequest request) {
        service.acknowledge(facilityId,eventId,request.note());
    }

    public record PolicyRequest(@Min(1) @Max(1440) int responseWindowMinutes,
        @Min(1) @Max(1440) int repeatIntervalMinutes,@Min(1) @Max(5) int maxLevels) {}
    public record RecipientRequest(@Min(1) @Max(5) int level,@NotNull UUID userId) {}
    public record ApprovalRequest(@NotBlank @Size(max=4000) String note) {}
}
