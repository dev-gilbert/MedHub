package rw.medhub.platform.invitation;

import java.time.Instant;
import java.util.UUID;

/**
 * Provider boundary for invitation delivery. Implementations must not log the
 * token or full acceptance URL and should use idempotencyKey when supported.
 */
public interface InvitationDeliverySender {

    void send(InvitationDeliveryMessage message);

    record InvitationDeliveryMessage(
            UUID invitationId,
            String recipientEmail,
            String rawToken,
            Instant expiresAt,
            String idempotencyKey) {
    }
}
