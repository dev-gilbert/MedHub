package rw.medhub.platform.invitation;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * SMTP adapter for the isolated worker. Invitation tokens are used only to
 * construct the outgoing message and must never be logged or persisted here.
 */
@Component
@Profile("worker")
@ConditionalOnProperty(name = "medhub.invitation.smtp.enabled", havingValue = "true")
public class SmtpInvitationDeliverySender implements InvitationDeliverySender {
    private final JavaMailSender mailSender;
    private final String from;
    private final String publicBaseUrl;

    public SmtpInvitationDeliverySender(
            JavaMailSender mailSender,
            @Value("${medhub.invitation.smtp.from}") String from,
            @Value("${medhub.invitation.smtp.public-base-url}") String publicBaseUrl) {
        this.mailSender = mailSender;
        this.from = from;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    @Override
    public void send(InvitationDeliveryMessage message) {
        String acceptanceUrl = publicBaseUrl + "/?invite="
                + URLEncoder.encode(message.rawToken(), StandardCharsets.UTF_8);
        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom(from);
        mail.setTo(message.recipientEmail());
        mail.setSubject("Your invitation to MedHub");
        mail.setText("""
                You have been invited to join a healthcare organization on MedHub.

                Sign in with the email address this invitation was sent to, then accept your invitation:
                %s

                This invitation expires at %s. If you were not expecting this invitation, you can ignore this message.
                """.formatted(acceptanceUrl, message.expiresAt()));
        mailSender.send(mail);
    }
}
