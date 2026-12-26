package rw.medhub.patient;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/patients/{patientId}")
public class PatientGovernanceController {
    private final PatientGovernanceService governance;
    public PatientGovernanceController(PatientGovernanceService governance){this.governance=governance;}


    @GetMapping("/relationships")
    public List<Map<String,Object>> relationships(@PathVariable UUID facilityId,@PathVariable UUID patientId){
        return governance.relationships(facilityId,patientId);
    }

    @PostMapping("/relationships")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createRelationship(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @Valid @RequestBody RelationshipRequest r){
        return Map.of("id",governance.createRelationship(facilityId,patientId,
            new PatientGovernanceService.RelationshipInput(r.relatedPatientId(),r.relationshipType(),
                r.contactName(),r.contactPhone(),r.authorizationScope(),r.validFrom(),r.validUntil())));
    }


    @PostMapping("/relationships/{relationshipId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeRelationship(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @PathVariable UUID relationshipId,@Valid @RequestBody RevocationRequest r){
        governance.revokeRelationship(facilityId,patientId,relationshipId,r.reason());
    }

    @GetMapping("/representative-authorities")
    public List<Map<String,Object>> authorities(@PathVariable UUID facilityId,@PathVariable UUID patientId){
        return governance.authorities(facilityId,patientId);
    }

    @PostMapping("/representative-authorities")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createAuthority(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @Valid @RequestBody AuthorityRequest r){
        UUID id=governance.createAuthority(facilityId,patientId,new PatientGovernanceService.AuthorityInput(
            r.relationshipId(),r.authorityType(),r.scopes(),r.evidenceReference(),r.verificationMethod(),r.validFrom(),r.validUntil()));
        return Map.of("id",id);
    }

    @PostMapping("/representative-authorities/{authorityId}/reverify")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> reverifyAuthority(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @PathVariable UUID authorityId,@Valid @RequestBody ReverificationRequest r){
        AuthorityRequest a=r.authority();
        UUID id=governance.reverifyAuthority(facilityId,patientId,authorityId,r.reason(),
            new PatientGovernanceService.AuthorityInput(a.relationshipId(),a.authorityType(),a.scopes(),
                a.evidenceReference(),a.verificationMethod(),a.validFrom(),a.validUntil()));
        return Map.of("id",id);
    }

    @PostMapping("/representative-authorities/{authorityId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeAuthority(@PathVariable UUID facilityId,@PathVariable UUID patientId,@PathVariable UUID authorityId,
        @Valid @RequestBody RevocationRequest r){
        governance.revokeAuthority(facilityId,patientId,authorityId,r.reason());
    }

    @PostMapping("/consents")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> recordConsent(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @Valid @RequestBody ConsentRequest r){
        UUID id=governance.recordConsent(facilityId,patientId,new PatientGovernanceService.ConsentInput(
            r.consentType(),r.purposeCode(),r.status(),r.scopeJson(),r.policyVersion(),r.formVersion(),
            r.captureMethod(),r.representativeAuthorityId(),r.evidenceReference(),r.effectiveAt(),r.expiresAt()));
        return Map.of("id",id);
    }

    @GetMapping("/consents/effective")
    public Map<String,Object> effectiveConsent(@PathVariable UUID facilityId,@PathVariable UUID patientId,
        @RequestParam String consentType,@RequestParam String purposeCode){
        return governance.effectiveConsent(facilityId,patientId,consentType,purposeCode);
    }

    @GetMapping("/consents")
    public List<Map<String,Object>> consentHistory(@PathVariable UUID facilityId,@PathVariable UUID patientId){
        return governance.consentHistory(facilityId,patientId);
    }

    public record RelationshipRequest(UUID relatedPatientId,@NotBlank String relationshipType,
        @Size(max=180) String contactName,@Size(max=40) String contactPhone,@NotBlank String authorizationScope,
        OffsetDateTime validFrom,OffsetDateTime validUntil){}
    public record AuthorityRequest(UUID relationshipId,@NotBlank String authorityType,
        @NotEmpty @Size(max=6) List<@NotBlank String> scopes,@Size(max=240) String evidenceReference,
        @NotBlank String verificationMethod,OffsetDateTime validFrom,OffsetDateTime validUntil){}
    public record ReverificationRequest(@NotBlank @Size(min=5,max=2000) String reason,
        @Valid @jakarta.validation.constraints.NotNull AuthorityRequest authority){}
    public record RevocationRequest(@NotBlank @Size(min=5,max=2000) String reason){}
    public record ConsentRequest(@NotBlank @Size(max=60) String consentType,@NotBlank @Size(max=80) String purposeCode,
        @Pattern(regexp="^(GRANTED|REFUSED|WITHDRAWN|EXPIRED)$") String status,@Size(max=10000) String scopeJson,
        @NotBlank @Size(max=40) String policyVersion,@Size(max=40) String formVersion,
        @NotBlank @Pattern(regexp="^(IN_PERSON|PAPER_DIGITIZED|PATIENT_PORTAL|AUTHORIZED_PROXY)$") String captureMethod,
        UUID representativeAuthorityId,@Size(max=240) String evidenceReference,OffsetDateTime effectiveAt,OffsetDateTime expiresAt){}
}
