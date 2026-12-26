package rw.medhub.laboratory;

import java.util.*;
import java.time.LocalDate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/laboratory")
public class LaboratoryController {
    private final LaboratoryService lab;
    public LaboratoryController(LaboratoryService lab) { this.lab=lab; }

    @GetMapping("/metrics/turnaround")
    public Map<String,Object> turnaround(@PathVariable UUID facilityId,
        @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to) {
        LocalDate end=to==null?LocalDate.now():to;
        LocalDate start=from==null?end.minusDays(30):from;
        return lab.turnaroundMetrics(facilityId,start,end);
    }
    @GetMapping("/worklist")
    public List<Map<String,Object>> worklist(@PathVariable UUID facilityId) {
        return lab.worklist(facilityId);
    }
    @GetMapping("/critical-notifications")
    public List<Map<String,Object>> criticalNotifications(@PathVariable UUID facilityId) {
        return lab.criticalNotifications(facilityId);
    }
    @PostMapping("/critical-notifications/{id}/acknowledge") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledgeCritical(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Acknowledgement r) {
        lab.acknowledgeCritical(facilityId,id,r.note());
    }
    @PostMapping("/cases") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> register(@PathVariable UUID facilityId,@Valid @RequestBody OrderRequest r) {
        return Map.of("id",lab.register(facilityId,r.orderId()));
    }
    @PostMapping("/cases/{id}/specimen") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void specimen(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody SpecimenRequest r) {
        lab.specimen(facilityId,id,r.action(),r.detail());
    }
    @PutMapping("/cases/{id}/draft") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void draft(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody DraftRequest r) {
        lab.draft(facilityId,id,r.resultText(),r.criticalFlag(),r.criticalReason());
    }
    @PostMapping("/cases/{id}/verify") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> verify(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return Map.of("id",lab.verify(facilityId,id));
    }
    @GetMapping("/cases/{id}/results")
    public List<Map<String,Object>> results(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return lab.results(facilityId,id);
    }
    public record OrderRequest(@NotNull UUID orderId) {}
    public record SpecimenRequest(@NotBlank String action,@Size(max=500) String detail) {}
    public record DraftRequest(@NotBlank @Size(max=20000) String resultText,boolean criticalFlag,
        @Size(max=4000) String criticalReason) {}
    public record Acknowledgement(@NotBlank @Size(max=4000) String note) {}
    @PutMapping("/cases/{id}/amendment") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void amendment(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody AmendmentRequest r) {
        lab.amendmentDraft(facilityId,id,r.resultText(),r.reason(),r.criticalFlag(),r.criticalReason());
    }
    @PostMapping("/cases/{id}/amendment/verify") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> verifyAmendment(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return Map.of("id",lab.verifyAmendment(facilityId,id));
    }
    public record AmendmentRequest(@NotBlank @Size(max=20000) String resultText,@NotBlank @Size(max=4000) String reason,
        boolean criticalFlag,@Size(max=4000) String criticalReason) {}
}
