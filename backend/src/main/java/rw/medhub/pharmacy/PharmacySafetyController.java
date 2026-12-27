package rw.medhub.pharmacy;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/pharmacy/safety")
public class PharmacySafetyController {
    private final PharmacyService service;
    public PharmacySafetyController(PharmacyService service) { this.service=service; }

    @GetMapping("/patients/{patientId}/allergies")
    public java.util.List<Map<String,Object>> patientAllergies(@PathVariable UUID facilityId,@PathVariable UUID patientId) {
        return service.patientAllergies(facilityId,patientId);
    }
    @GetMapping("/formulary-rules")
    public java.util.List<Map<String,Object>> formularyRules(@PathVariable UUID facilityId) {
        return service.formularyRules(facilityId);
    }
    @GetMapping("/interaction-rules")
    public java.util.List<Map<String,Object>> interactionRules(@PathVariable UUID facilityId) {
        return service.interactionRules(facilityId);
    }
    @GetMapping("/dose-limits")
    public java.util.List<Map<String,Object>> doseLimits(@PathVariable UUID facilityId) {
        return service.doseLimits(facilityId);
    }

    @GetMapping("/return-policies")
    public java.util.List<Map<String,Object>> returnPolicies(@PathVariable UUID facilityId) {
        return service.returnPolicies(facilityId);
    }
    @PostMapping("/return-policies") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> returnPolicy(@PathVariable UUID facilityId,@Valid @RequestBody ReturnPolicyRequest request) {
        return Map.of("id",service.createReturnPolicy(facilityId,request.allowRestockSealedUnopened(),
            request.requireStorageIntegrity()));
    }
    @PostMapping("/return-policies/{id}/retire") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retireReturnPolicy(@PathVariable UUID facilityId,@PathVariable UUID id) {
        service.retireReturnPolicy(facilityId,id);
    }
    @PostMapping("/return-policies/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveReturnPolicy(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody NoteRequest request) {
        service.approveReturnPolicy(facilityId,id,request.note());
    }

    @PostMapping("/patients/{patientId}/allergies") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> recordAllergy(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @Valid @RequestBody AllergyRequest request) {
        return Map.of("id",service.recordMedicationAllergy(facilityId,patientId,request.medicationId(),
            request.allergenCode(),request.allergenLabel(),request.reaction(),request.severity()));
    }

    @PostMapping("/allergies/{id}/resolve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolveAllergy(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody NoteRequest request) {
        service.resolveMedicationAllergy(facilityId,id,request.note());
    }

    @PostMapping("/formulary-rules") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> formulary(@PathVariable UUID facilityId,@Valid @RequestBody FormularyRequest request) {
        return Map.of("id",service.createFormularyRule(facilityId,request.medicationId(),request.decision(),request.clinicalNote()));
    }

    @PostMapping("/formulary-rules/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveFormulary(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody NoteRequest request) {
        service.approveFormularyRule(facilityId,id,request.note());
    }

    @PostMapping("/interaction-rules") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> interaction(@PathVariable UUID facilityId,@Valid @RequestBody InteractionRequest request) {
        return Map.of("id",service.createInteractionRule(facilityId,request.medicationAId(),request.medicationBId(),
            request.severity(),request.action(),request.clinicalNote()));
    }

    @PostMapping("/interaction-rules/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveInteraction(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody NoteRequest request) {
        service.approveInteractionRule(facilityId,id,request.note());
    }

    @PostMapping("/dose-limits") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> doseLimit(@PathVariable UUID facilityId,@Valid @RequestBody DoseLimitRequest request) {
        return Map.of("id",service.createDoseLimit(facilityId,request.medicationId(),request.doseUnit(),
            request.maxSingleDose(),request.maxDailyDose(),request.clinicalNote()));
    }

    @PostMapping("/dose-limits/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveDoseLimit(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody NoteRequest request) {
        service.approveDoseLimit(facilityId,id,request.note());
    }

    public record ReturnPolicyRequest(boolean allowRestockSealedUnopened,boolean requireStorageIntegrity) {}
    public record AllergyRequest(@NotNull UUID medicationId,@NotBlank @Size(max=100) String allergenCode,
        @NotBlank @Size(max=180) String allergenLabel,@NotBlank @Size(max=4000) String reaction,
        @NotBlank @Size(max=30) String severity) {}
    public record FormularyRequest(@NotNull UUID medicationId,@NotBlank @Size(max=20) String decision,
        @NotBlank @Size(max=4000) String clinicalNote) {}
    public record InteractionRequest(@NotNull UUID medicationAId,@NotNull UUID medicationBId,
        @NotBlank @Size(max=20) String severity,@NotBlank @Size(max=20) String action,
        @NotBlank @Size(max=4000) String clinicalNote) {}
    public record DoseLimitRequest(@NotNull UUID medicationId,@NotBlank @Size(max=40) String doseUnit,
        @NotNull @DecimalMin("0.0001") @Digits(integer=8,fraction=4) BigDecimal maxSingleDose,
        @NotNull @DecimalMin("0.0001") @Digits(integer=8,fraction=4) BigDecimal maxDailyDose,
        @NotBlank @Size(max=4000) String clinicalNote) {}
    public record NoteRequest(@NotBlank @Size(max=4000) String note) {}
}
