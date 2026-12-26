package rw.medhub.platform.organization;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/onboarding")
public class OrganizationOnboardingController {
    private final OrganizationOnboardingService onboarding;

    public OrganizationOnboardingController(OrganizationOnboardingService onboarding) {
        this.onboarding = onboarding;
    }

    @PostMapping("/organizations")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationOnboardingService.OnboardingResult onboard(
            @Valid @RequestBody Request request,
            @AuthenticationPrincipal Jwt jwt) {
        try {
            return onboarding.onboard(new OrganizationOnboardingService.OnboardingRequest(
                request.legalName(), request.displayName(), request.countryCode(),
                request.registrationNumber(), request.taxIdentificationNumber(),
                request.contactEmail(), request.contactPhone(),
                request.facilityCode(), request.facilityName(), request.facilityType(),
                request.facilityAddress(), request.facilityDistrict(), request.facilityProvince(),
                request.facilityPhone(), request.facilityEmail()
            ), jwt);
        } catch (SecurityException exception) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Verified identity required");
        }
    }

    public record Request(
        @NotBlank @Size(min = 2, max = 200) String legalName,
        @NotBlank @Size(min = 2, max = 160) String displayName,
        @NotBlank @Pattern(regexp = "^[A-Za-z]{2}$") String countryCode,
        @Size(max = 100) String registrationNumber,
        @Size(max = 100) String taxIdentificationNumber,
        @Email @Size(max = 320) String contactEmail,
        @Size(max = 40) String contactPhone,
        @NotBlank @Size(min = 2, max = 40) @Pattern(regexp = "^[A-Za-z0-9_-]+$") String facilityCode,
        @NotBlank @Size(min = 2, max = 180) String facilityName,
        @NotBlank @Pattern(regexp = "^(HOSPITAL|CLINIC|HEALTH_CENTRE|DISPENSARY|OTHER)$") String facilityType,
        @Size(max = 240) String facilityAddress,
        @Size(max = 120) String facilityDistrict,
        @Size(max = 120) String facilityProvince,
        @Size(max = 40) String facilityPhone,
        @Email @Size(max = 320) String facilityEmail
    ) {}
}
