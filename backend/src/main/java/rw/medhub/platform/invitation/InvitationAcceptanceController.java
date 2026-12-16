package rw.medhub.platform.invitation;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated invitation acceptance; tenant and identity are never request-body inputs. */
@RestController
@RequestMapping("/api/v1/invitations")
public class InvitationAcceptanceController {
    private final InvitationAcceptanceService acceptanceService;

    public InvitationAcceptanceController(InvitationAcceptanceService acceptanceService) {
        this.acceptanceService = acceptanceService;
    }

    @PostMapping("/accept")
    public ResponseEntity<?> accept(
            @Valid @RequestBody AcceptInvitationRequest request,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest servletRequest) {
        InvitationAcceptanceService.AcceptanceOutcome outcome =
                acceptanceService.acceptDetailed(request.token(), jwt, servletRequest.getRemoteAddr());
        return switch (outcome.result()) {
            case ACCEPTED -> ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache, must-revalidate")
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .body(new AcceptedInvitation(outcome.tenantId()));
            case RATE_LIMITED -> response(429);
            case INVALID, EXPIRED -> response(400);
        };
    }

    private ResponseEntity<Void> response(int status) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache, must-revalidate")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .build();
    }

    public record AcceptedInvitation(UUID tenantId) {}
    public record AcceptInvitationRequest(@NotBlank @Size(min = 32, max = 512) String token) {}
}
