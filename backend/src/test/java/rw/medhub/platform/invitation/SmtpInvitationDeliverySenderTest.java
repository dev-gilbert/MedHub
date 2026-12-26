package rw.medhub.platform.invitation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.mockito.ArgumentCaptor;

class SmtpInvitationDeliverySenderTest {
    @Test
    void acceptanceTokenIsPlacedInFragmentRatherThanRequestQuery() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        SmtpInvitationDeliverySender sender = new SmtpInvitationDeliverySender(
            mailSender, "invites@example.test", "https://medhub.example.test/");
        sender.send(new InvitationDeliverySender.InvitationDeliveryMessage(
            UUID.randomUUID(), "invitee@example.test", "a-random-one-time-token",
            Instant.parse("2026-12-18T12:00:00Z"), "idempotency-key"));

        ArgumentCaptor<SimpleMailMessage> message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(message.capture());
        String body = message.getValue().getText();
        assertTrue(body.contains("https://medhub.example.test/#invite=a-random-one-time-token"));
        assertFalse(body.contains("?invite="));
    }
}
