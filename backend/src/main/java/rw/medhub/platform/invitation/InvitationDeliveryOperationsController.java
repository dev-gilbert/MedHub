package rw.medhub.platform.invitation;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Tenant-scoped operator endpoints. Never returns recipients, tokens or ciphertext. */
@RestController
@RequestMapping("/api/v1/operations/invitation-delivery")
public class InvitationDeliveryOperationsController {
    private final InvitationDeliveryOperationsService operations;
    public InvitationDeliveryOperationsController(InvitationDeliveryOperationsService operations) {
        this.operations = operations;
    }

    @GetMapping("/health")
    @PreAuthorize("@medHubAuthorization.hasPermission(null, 'invitation.operations.read')")
    public InvitationDeliveryOperationsService.QueueHealth health() {
        return operations.queueHealth();
    }

    @GetMapping("/dead-letters")
    @PreAuthorize("@medHubAuthorization.hasPermission(null, 'invitation.operations.read')")
    public List<InvitationDeliveryOperationsService.DeadLetter> deadLetters(
            @RequestParam(defaultValue = "50") int limit) {
        return operations.deadLetters(limit);
    }

    @PostMapping("/dead-letters/{id}/replay")
    @PreAuthorize("@medHubAuthorization.hasPermission(null, 'invitation.delivery.replay')")
    public Map<String, Boolean> replay(@PathVariable UUID id) {
        return Map.of("replayed", operations.replay(id));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("@medHubAuthorization.hasPermission(null, 'invitation.delivery.cancel')")
    public Map<String, Boolean> cancel(@PathVariable UUID id) {
        return Map.of("cancelled", operations.cancel(id));
    }
}
