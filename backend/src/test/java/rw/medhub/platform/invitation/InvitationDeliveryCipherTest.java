package rw.medhub.platform.invitation;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InvitationDeliveryCipherTest {

    private static final String KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    @Test
    void encryptsAndDecryptsWithAuthenticatedContext() {
        InvitationDeliveryCipher cipher = new InvitationDeliveryCipher(KEY, "test-v1");
        String token = "synthetic-invitation-token-not-for-production";
        String context = "tenant:outbox:invitation";

        InvitationDeliveryCipher.EncryptedPayload encrypted = cipher.encrypt(token, context);

        assertFalse(new String(encrypted.ciphertext(), StandardCharsets.UTF_8).contains(token));
        assertEquals(token, cipher.decrypt(encrypted.ciphertext(), context, "test-v1"));
    }

    @Test
    void decryptsPreviousKeyVersionsDuringRotation() {
        String oldKey = Base64.getEncoder().encodeToString(
                "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        String newKey = Base64.getEncoder().encodeToString(
                "abcdef0123456789abcdef0123456789".getBytes(StandardCharsets.UTF_8));
        InvitationDeliveryCipher oldCipher = new InvitationDeliveryCipher(oldKey, "key-v1");
        var oldPayload = oldCipher.encrypt("rotating-token", "tenant-bound-context");

        InvitationDeliveryCipher rotatedCipher = new InvitationDeliveryCipher(
                newKey, "key-v2", "key-v1=" + oldKey);

        assertEquals("key-v2", rotatedCipher.encrypt("new-token", "tenant-bound-context").keyVersion());
        assertEquals("rotating-token", rotatedCipher.decrypt(
                oldPayload.ciphertext(), "tenant-bound-context", oldPayload.keyVersion()));
    }

    @Test
    void rejectsCiphertextWhenAssociatedDataChanges() {
        InvitationDeliveryCipher cipher = new InvitationDeliveryCipher(KEY, "test-v1");
        InvitationDeliveryCipher.EncryptedPayload encrypted = cipher.encrypt("token", "expected-context");

        assertThrows(IllegalStateException.class,
                () -> cipher.decrypt(encrypted.ciphertext(), "different-context", "test-v1"));
    }

    @Test
    void rejectsUnknownKeyVersionAndInvalidKeyLength() {
        InvitationDeliveryCipher cipher = new InvitationDeliveryCipher(KEY, "test-v1");
        InvitationDeliveryCipher.EncryptedPayload encrypted = cipher.encrypt("token", "context");

        assertThrows(IllegalStateException.class,
                () -> cipher.decrypt(encrypted.ciphertext(), "context", "retired-v0"));
        assertThrows(IllegalStateException.class,
                () -> new InvitationDeliveryCipher(Base64.getEncoder().encodeToString(new byte[16]), "bad"));
    }
}
