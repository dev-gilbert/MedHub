package rw.medhub.pharmacy;

import java.util.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/pharmacy")
public class PharmacyController {
    private final PharmacyService service;
    public PharmacyController(PharmacyService service) { this.service=service; }
    @GetMapping("/catalog") public List<Map<String,Object>> catalog(@PathVariable UUID facilityId) { return service.catalog(facilityId); }
    @PostMapping("/catalog") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> medication(@PathVariable UUID facilityId,@Valid @RequestBody Medication r) {
        return Map.of("id",service.medication(facilityId,r.code(),r.name(),r.strength(),r.unit()));
    }
    @PostMapping("/lots") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> lot(@PathVariable UUID facilityId,@Valid @RequestBody Lot r) {
        return Map.of("id",service.lot(facilityId,r.medicationId(),r.lotNumber(),r.expiryDate()));
    }
    @PostMapping("/prescriptions") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> prescribe(@PathVariable UUID facilityId,@Valid @RequestBody Prescription r) {
        return Map.of("id",service.prescribe(facilityId,r.encounterId(),r.patientId(),r.medicationId(),r.quantity(),
            r.doseInstruction(),r.routeCode(),r.frequencyInstruction(),r.durationInstruction(),r.instructions(),
            r.doseAmount(),r.doseUnit(),r.frequencyPerDay(),r.durationDays()));
    }
    @GetMapping("/patients/{patientId}/medication-history")
    public List<Map<String,Object>> medicationHistory(@PathVariable UUID facilityId,@PathVariable UUID patientId) {
        return service.medicationHistory(facilityId,patientId);
    }
    @GetMapping("/substitution-requests")
    public List<Map<String,Object>> substitutionRequests(@PathVariable UUID facilityId) {
        return service.substitutionRequests(facilityId);
    }
    @PostMapping("/prescriptions/{prescriptionId}/substitution-requests")
    public Map<String,Object> requestSubstitution(@PathVariable UUID facilityId,@PathVariable UUID prescriptionId,
        @Valid @RequestBody SubstitutionRequest r) {
        return Map.of("id",service.requestSubstitution(facilityId,prescriptionId,
            r.substituteMedicationId(),r.reason(),r.idempotencyKey()));
    }
    @PostMapping("/substitution-requests/{id}/decision") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decideSubstitution(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody SubstitutionDecision r) {
        service.decideSubstitution(facilityId,id,r.decision(),r.note());
    }
    @GetMapping("/administrations/worklist")
    public List<Map<String,Object>> administrationWorklist(@PathVariable UUID facilityId) {
        return service.administrationWorklist(facilityId);
    }
    @PostMapping("/dispense-movements/{movementId}/administrations")
    public Map<String,Object> recordAdministration(@PathVariable UUID facilityId,@PathVariable UUID movementId,
        @Valid @RequestBody AdministrationRequest r) {
        return Map.of("id",service.recordAdministration(facilityId,movementId,
            new PharmacyService.AdministrationInput(r.outcome(),r.quantity(),r.routeCode(),r.reason(),r.idempotencyKey())));
    }
    @GetMapping("/patients/{patientId}/administration-history")
    public List<Map<String,Object>> administrationHistory(@PathVariable UUID facilityId,@PathVariable UUID patientId) {
        return service.administrationHistory(facilityId,patientId);
    }
    @GetMapping("/prescriptions") public List<Map<String,Object>> worklist(@PathVariable UUID facilityId) { return service.worklist(facilityId); }
    @PostMapping("/prescriptions/{id}/review") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void review(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Review r) {
        service.review(facilityId,id,r.approve(),r.note());
    }
    @PostMapping("/prescriptions/{id}/dispense")
    public Map<String,UUID> dispense(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Dispense r) {
        return Map.of("movementId",service.dispense(facilityId,id,r.lotId(),r.idempotencyKey(),r.quantity()));
    }
    @PostMapping("/prescriptions/{id}/cancel") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Cancellation r) {
        service.cancelPrescription(facilityId,id,r.reason());
    }
    @PostMapping("/dispense-movements/{movementId}/returns") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> returnDispense(@PathVariable UUID facilityId,@PathVariable UUID movementId,@Valid @RequestBody DispenseReturn r) {
        return Map.of("id",service.returnDispense(facilityId,movementId,r.quantity(),r.reason(),
            r.confirmedUnadministered(),r.condition(),r.storageIntegrityConfirmed(),r.restockRequested(),
            r.restockApprovalNote(),r.idempotencyKey()));
    }
    @GetMapping("/inventory") public List<Map<String,Object>> inventory(@PathVariable UUID facilityId) { return service.inventory(facilityId); }
    @GetMapping("/ledger") public List<Map<String,Object>> ledger(@PathVariable UUID facilityId) { return service.ledger(facilityId); }
    @PostMapping("/movements")
    public Map<String,UUID> stock(@PathVariable UUID facilityId,@Valid @RequestBody Stock r) {
        return Map.of("id",service.stock(facilityId,r.lotId(),r.kind(),r.quantity(),r.reason(),r.idempotencyKey()));
    }
    public record Medication(@NotBlank @Size(max=80) String code,@NotBlank @Size(max=180) String name,
        @NotBlank @Size(max=80) String strength,@NotBlank @Size(max=40) String unit) {}
    public record Lot(@NotNull UUID medicationId,@NotBlank @Size(max=100) String lotNumber,@NotNull LocalDate expiryDate) {}
    public record Prescription(@NotNull UUID encounterId,@NotNull UUID patientId,@NotNull UUID medicationId,
        @NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,
        @NotBlank @Size(max=160) String doseInstruction,@NotBlank @Size(max=40) String routeCode,
        @NotBlank @Size(max=120) String frequencyInstruction,@NotBlank @Size(max=120) String durationInstruction,
        @NotBlank @Size(max=4000) String instructions,
        @DecimalMin("0.0001") @Digits(integer=8,fraction=4) BigDecimal doseAmount,
        @Size(max=40) String doseUnit,@DecimalMin("0.01") @Digits(integer=4,fraction=2) BigDecimal frequencyPerDay,
        @Min(1) @Max(3650) Integer durationDays) {}
    public record Review(boolean approve,@NotBlank @Size(max=4000) String note) {}
    public record Dispense(@NotNull UUID lotId,@DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,@NotBlank @Size(max=120) String idempotencyKey) {}
    public record Cancellation(@NotBlank @Size(max=4000) String reason) {}
    public record DispenseReturn(@NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,
        @NotBlank @Size(max=4000) String reason,@jakarta.validation.constraints.AssertTrue boolean confirmedUnadministered,
        @Size(max=30) String condition,boolean storageIntegrityConfirmed,boolean restockRequested,
        @Size(max=4000) String restockApprovalNote,@NotBlank @Size(max=120) String idempotencyKey) {}
    public record SubstitutionRequest(@NotNull UUID substituteMedicationId,
        @NotBlank @Size(max=4000) String reason,@NotBlank @Size(max=120) String idempotencyKey) {}
    public record SubstitutionDecision(@NotBlank @Size(max=20) String decision,
        @NotBlank @Size(max=4000) String note) {}
    public record AdministrationRequest(@NotBlank @Size(max=30) String outcome,
        @DecimalMin("0.000") @Digits(integer=9,fraction=3) BigDecimal quantity,
        @Size(max=40) String routeCode,@Size(max=4000) String reason,
        @NotBlank @Size(max=120) String idempotencyKey) {}
    public record Stock(@NotNull UUID lotId,@NotBlank String kind,@NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,
        @NotBlank @Size(max=4000) String reason,@NotBlank @Size(max=120) String idempotencyKey) {}
}
