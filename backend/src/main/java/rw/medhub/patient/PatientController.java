package rw.medhub.patient;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/patients")
public class PatientController {
    private final PatientService patients;

    public PatientController(PatientService patients) {
        this.patients = patients;
    }

    @GetMapping
    public List<PatientService.PatientSummary> search(
            @PathVariable UUID facilityId,
            @RequestParam String query) {
        return patients.search(facilityId, query);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PatientService.PatientSummary register(
            @PathVariable UUID facilityId,
            @Valid @RequestBody RegisterPatientRequest request) {
        return patients.register(facilityId, new PatientService.RegisterPatient(
            request.givenName(), request.middleName(), request.familyName(), request.dateOfBirth(),
            request.birthDateEstimated(), request.administrativeSex(), request.phone(), request.email(),
            request.addressLine(), request.district(), request.province(), request.countryCode(),
            request.preferredLanguage(), request.identifierType(), request.identifierValue(), request.assigningAuthority()));
    }

    @PostMapping("/duplicate-reviews")
    @ResponseStatus(HttpStatus.CREATED)
    public DuplicateReviewResponse openDuplicateReview(
            @PathVariable UUID facilityId,
            @Valid @RequestBody DuplicateReviewRequest request) {
        UUID id = patients.openDuplicateReview(facilityId, request.candidatePatientId(),
            request.possibleMatchPatientId(), request.reason());
        return new DuplicateReviewResponse(id, "OPEN");
    }

    @PostMapping("/{patientId}/facility-access")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void grantFacilityAccess(@PathVariable UUID facilityId, @PathVariable UUID patientId,
            @Valid @RequestBody FacilityAccessRequest request) {
        patients.grantFacilityAccess(facilityId, patientId, request.targetFacilityId(), request.reason());
    }

    @PostMapping("/{patientId}/facility-access/{targetFacilityId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeFacilityAccess(@PathVariable UUID targetFacilityId, @PathVariable UUID patientId,
            @Valid @RequestBody RevokeFacilityAccessRequest request) {
        patients.revokeFacilityAccess(targetFacilityId, patientId, request.reason());
    }

    @ExceptionHandler(PatientService.PossibleDuplicateException.class)
    public ResponseEntity<DuplicateCandidatesResponse> possibleDuplicates(
            PatientService.PossibleDuplicateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new DuplicateCandidatesResponse("POSSIBLE_DUPLICATES_REQUIRE_REVIEW", exception.getMessage(),
                exception.candidates()));
    }

    public record RegisterPatientRequest(
        @NotBlank @Size(min=1,max=120) String givenName,
        @Size(max=120) String middleName,
        @NotBlank @Size(min=1,max=120) String familyName,
        LocalDate dateOfBirth,
        boolean birthDateEstimated,
        @Pattern(regexp="^(FEMALE|MALE|INTERSEX|UNKNOWN|NOT_RECORDED)$") String administrativeSex,
        @Size(max=40) String phone,
        @Email @Size(max=320) String email,
        @Size(max=240) String addressLine,
        @Size(max=120) String district,
        @Size(max=120) String province,
        @Pattern(regexp="^[A-Za-z]{2}$") String countryCode,
        @Pattern(regexp="^[a-z]{2}(-[A-Z]{2})?$") String preferredLanguage,
        @Size(max=40) String identifierType,
        @Size(max=160) String identifierValue,
        @Size(max=120) String assigningAuthority) {}

    public record FacilityAccessRequest(UUID targetFacilityId,
        @NotBlank @Pattern(regexp="^(CARE_TRANSFER|CONTINUITY_OF_CARE|RECORDS_REQUEST)$") String reason) {}

    public record RevokeFacilityAccessRequest(@NotBlank @Size(min=5,max=1000) String reason) {}

    public record DuplicateReviewRequest(
        UUID candidatePatientId,
        UUID possibleMatchPatientId,
        @NotBlank @Size(min=5,max=1000) String reason) {}

    public record DuplicateReviewResponse(UUID id, String status) {}
    public record DuplicateCandidatesResponse(String code, String message,
        List<PatientService.PatientSummary> candidates) {}
}
