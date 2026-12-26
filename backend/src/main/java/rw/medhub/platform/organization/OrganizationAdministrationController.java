package rw.medhub.platform.organization;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/organization")
public class OrganizationAdministrationController {
    private final OrganizationAdministrationService admin;

    public OrganizationAdministrationController(OrganizationAdministrationService admin) {
        this.admin = admin;
    }

    @GetMapping
    public OrganizationAdministrationService.OrganizationProfile profile(@RequestParam(required=false) UUID facilityId) { return admin.profile(facilityId); }

    @GetMapping("/facilities")
    public List<OrganizationAdministrationService.Facility> facilities() { return admin.facilities(); }

    @PostMapping("/facilities")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationAdministrationService.Facility createFacility(@Valid @RequestBody FacilityRequest request) {
        return admin.createFacility(new OrganizationAdministrationService.FacilityInput(
            request.code(),request.name(),request.facilityType(),request.addressLine(),
            request.district(),request.province(),request.phone(),request.email()));
    }

    @PatchMapping("/facilities/{facilityId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void facilityStatus(@PathVariable UUID facilityId, @Valid @RequestBody StatusRequest request) {
        admin.facilityStatus(facilityId, request.status());
    }

    @GetMapping("/facilities/{facilityId}/departments")
    public List<OrganizationAdministrationService.Department> departments(@PathVariable UUID facilityId) {
        return admin.departments(facilityId);
    }

    @PostMapping("/facilities/{facilityId}/departments")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationAdministrationService.Department createDepartment(
            @PathVariable UUID facilityId, @Valid @RequestBody DepartmentRequest request) {
        return admin.createDepartment(facilityId,new OrganizationAdministrationService.DepartmentInput(
            request.code(),request.name(),request.departmentType()));
    }

    @PatchMapping("/facilities/{facilityId}/departments/{departmentId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void departmentStatus(@PathVariable UUID facilityId,@PathVariable UUID departmentId,
            @Valid @RequestBody StatusRequest request) {
        admin.departmentStatus(facilityId,departmentId,request.status());
    }

    @GetMapping("/facilities/{facilityId}/departments/{departmentId}/service-points")
    public List<OrganizationAdministrationService.ServicePoint> servicePoints(
            @PathVariable UUID facilityId,@PathVariable UUID departmentId) {
        return admin.servicePoints(facilityId,departmentId);
    }

    @PostMapping("/facilities/{facilityId}/departments/{departmentId}/service-points")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationAdministrationService.ServicePoint createServicePoint(
            @PathVariable UUID facilityId,@PathVariable UUID departmentId,
            @Valid @RequestBody ServicePointRequest request) {
        return admin.createServicePoint(facilityId,departmentId,
            new OrganizationAdministrationService.ServicePointInput(request.code(),request.name(),request.servicePointType()));
    }

    @PatchMapping("/facilities/{facilityId}/departments/{departmentId}/service-points/{servicePointId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void servicePointStatus(@PathVariable UUID facilityId,@PathVariable UUID departmentId,
            @PathVariable UUID servicePointId,@Valid @RequestBody StatusRequest request) {
        admin.servicePointStatus(facilityId,departmentId,servicePointId,request.status());
    }

    @GetMapping("/roles")
    public List<OrganizationAdministrationService.Role> roles(@RequestParam(required=false) UUID facilityId) {
        return admin.roles(facilityId);
    }

    @GetMapping("/members")
    public List<OrganizationAdministrationService.Member> members(@RequestParam(required=false) UUID facilityId) { return admin.members(facilityId); }

    @PatchMapping("/members/{membershipId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void membershipStatus(@PathVariable UUID membershipId, @Valid @RequestBody MembershipStatusRequest request) {
        admin.membershipStatus(membershipId, request.status());
    }

    @GetMapping("/invitations")
    public List<OrganizationAdministrationService.Invitation> invitations(
            @RequestParam(required=false) UUID facilityId) {
        return admin.invitations(facilityId);
    }

    @PostMapping("/invitations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public InvitationResponse invite(@Valid @RequestBody InvitationRequest request) {
        var result=admin.invite(request.email(),request.roleId(),request.facilityId());
        return new InvitationResponse(result.id(),result.email(),result.expiresAt());
    }

    @DeleteMapping("/invitations/{invitationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeInvitation(@PathVariable UUID invitationId) { admin.revokeInvitation(invitationId); }

    public record FacilityRequest(
        @NotBlank @Size(min=2,max=40) @Pattern(regexp="^[A-Za-z0-9_-]+$") String code,
        @NotBlank @Size(min=2,max=180) String name,
        @NotBlank @Pattern(regexp="^(HOSPITAL|CLINIC|HEALTH_CENTRE|DISPENSARY|OTHER)$") String facilityType,
        @Size(max=240) String addressLine,@Size(max=120) String district,@Size(max=120) String province,
        @Size(max=40) String phone,@Email @Size(max=320) String email) {}
    public record DepartmentRequest(
        @NotBlank @Size(min=2,max=40) @Pattern(regexp="^[A-Za-z0-9_-]+$") String code,
        @NotBlank @Size(min=2,max=160) String name,
        @NotBlank @Pattern(regexp="^(CLINICAL|DIAGNOSTIC|ADMINISTRATIVE|SUPPORT|OTHER)$") String departmentType) {}
    public record ServicePointRequest(
        @NotBlank @Size(min=2,max=40) @Pattern(regexp="^[A-Za-z0-9_-]+$") String code,
        @NotBlank @Size(min=2,max=160) String name,
        @NotBlank @Pattern(regexp="^(RECEPTION|TRIAGE|CONSULTATION|LABORATORY|IMAGING|PHARMACY|CASHIER|OTHER)$") String servicePointType) {}
    public record StatusRequest(@NotBlank @Pattern(regexp="^(ACTIVE|INACTIVE)$") String status) {}
    public record MembershipStatusRequest(@NotBlank @Pattern(regexp="^(ACTIVE|SUSPENDED)$") String status) {}
    public record InvitationRequest(@Email @NotBlank @Size(max=320) String email,
        @NotNull UUID roleId, UUID facilityId) {}
    public record InvitationResponse(UUID id,String email,java.time.Instant expiresAt) {}
}
