package rw.medhub.platform.invitation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Authenticated encryption for short-lived invitation delivery secrets.
 * The configured key must be a 32-byte AES key encoded as Base64.
 */
@Component
public class InvitationDeliveryCipher {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom secureRandom = new SecureRandom();
    private final SecretKeySpec key;
    private final String keyVersion;

    public InvitationDeliveryCipher(
            @Value("${medhub.security.invitation-delivery-encryption-key-base64}") String encodedKey,
            @Value("${medhub.security.invitation-delivery-encryption-key-version}") String keyVersion) {
        try {
            byte[] decoded = Base64.getDecoder().decode(encodedKey);
            if (decoded.length != 32) {
                throw new IllegalArgumentException("Invitation delivery encryption key must decode to 32 bytes");
            }
            this.key = new SecretKeySpec(decoded, "AES");
            this.keyVersion = keyVersion;
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Invalid invitation delivery encryption configuration", exception);
        }
    }

    public EncryptedPayload encrypt(String plaintext, String associatedData) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedPayload(ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce).put(encrypted).array(), keyVersion);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not encrypt invitation delivery payload", exception);
        }
    }

    public String decrypt(byte[] payload, String associatedData, String expectedKeyVersion) {
        if (!keyVersion.equals(expectedKeyVersion)) {
            throw new IllegalStateException("Unsupported invitation delivery encryption key version");
        }
        if (payload == null || payload.length <= NONCE_BYTES) {
            throw new IllegalArgumentException("Invalid encrypted invitation delivery payload");
        }
        try {
            ByteBuffer buffer = ByteBuffer.wrap(payload);
            byte[] nonce = new byte[NONCE_BYTES];
            buffer.get(nonce);
            byte[] encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Invitation delivery payload authentication failed", exception);
        }
    }

    public record EncryptedPayload(byte[] ciphertext, String keyVersion) {
    }
}
