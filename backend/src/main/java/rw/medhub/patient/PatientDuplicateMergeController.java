package rw.medhub.patient;

import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/patient-governance")
public class PatientDuplicateMergeController {
    private final PatientDuplicateMergeService merges;
    public PatientDuplicateMergeController(PatientDuplicateMergeService merges){this.merges=merges;}


    @GetMapping("/duplicate-reviews")
    public java.util.List<Map<String,Object>> duplicateReviews(@PathVariable UUID facilityId){
        return merges.duplicateReviews(facilityId);
    }

    @GetMapping("/merge-requests")
    public java.util.List<Map<String,Object>> mergeRequests(@PathVariable UUID facilityId){
        return merges.mergeRequests(facilityId);
    }

    @PostMapping("/duplicate-reviews/{reviewId}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decide(@PathVariable UUID facilityId,@PathVariable UUID reviewId,@Valid @RequestBody DecisionRequest r){
        merges.decideReview(facilityId,reviewId,r.decision(),r.reason());
    }

    @PostMapping("/duplicate-reviews/{reviewId}/merge-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> propose(@PathVariable UUID facilityId,@PathVariable UUID reviewId,@Valid @RequestBody ProposalRequest r){
        return Map.of("id",merges.proposeMerge(facilityId,reviewId,r.survivingPatientId(),r.mergedPatientId(),r.reason()));
    }

    @PostMapping("/merge-requests/{requestId}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approve(@PathVariable UUID facilityId,@PathVariable UUID requestId,@Valid @RequestBody ApprovalRequest r){
        merges.approveMerge(facilityId,requestId,r.reason());
    }

    @PostMapping("/merge-requests/{requestId}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reject(@PathVariable UUID facilityId,@PathVariable UUID requestId,@Valid @RequestBody ApprovalRequest r){
        merges.rejectMerge(facilityId,requestId,r.reason());
    }

    @PostMapping("/merge-requests/{requestId}/execute")
    public PatientDuplicateMergeService.MergeResult execute(@PathVariable UUID facilityId,@PathVariable UUID requestId){
        return merges.executeMerge(facilityId,requestId);
    }

    public record DecisionRequest(@NotBlank String decision,@NotBlank @Size(min=5,max=2000) String reason){}
    public record ProposalRequest(@NotNull UUID survivingPatientId,@NotNull UUID mergedPatientId,
        @NotBlank @Size(min=10,max=4000) String reason){}
    public record ApprovalRequest(@NotBlank @Size(min=10,max=4000) String reason){}
}
