package rw.medhub.platform.invitation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM for short-lived invitation delivery secrets. New payloads use
 * the active key; previous key versions remain decryptable during rotation.
 */
@Component
public class InvitationDeliveryCipher {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom secureRandom = new SecureRandom();
    private final SecretKeySpec activeKey;
    private final String activeKeyVersion;
    private final Map<String, SecretKeySpec> decryptionKeys;

    @Autowired
    public InvitationDeliveryCipher(
            @Value("${medhub.security.invitation-delivery-encryption-key-base64}") String activeKeyBase64,
            @Value("${medhub.security.invitation-delivery-encryption-key-version}") String activeKeyVersion,
            @Value("${medhub.security.invitation-delivery-previous-keys:}") String previousKeys) {
        this.activeKey = decodeKey(activeKeyBase64);
        if (activeKeyVersion == null || activeKeyVersion.isBlank()) {
            throw new IllegalStateException("Invitation delivery encryption key version is required");
        }
        this.activeKeyVersion = activeKeyVersion.trim();
        this.decryptionKeys = new HashMap<>();
        this.decryptionKeys.put(this.activeKeyVersion, this.activeKey);

        if (previousKeys != null && !previousKeys.isBlank()) {
            for (String entry : previousKeys.split(";")) {
                String[] parts = entry.trim().split("=", 2);
                if (parts.length != 2 || parts[0].isBlank()) {
                    throw new IllegalStateException("Previous invitation encryption keys must use version=base64 entries");
                }
                String version = parts[0].trim();
                if (decryptionKeys.putIfAbsent(version, decodeKey(parts[1].trim())) != null) {
                    throw new IllegalStateException("Duplicate invitation delivery encryption key version");
                }
            }
        }
    }

    /** Test-friendly constructor for a single active key. */
    public InvitationDeliveryCipher(String activeKeyBase64, String activeKeyVersion) {
        this(activeKeyBase64, activeKeyVersion, "");
    }

    public EncryptedPayload encrypt(String plaintext, String associatedData) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, activeKey, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedPayload(ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce).put(encrypted).array(), activeKeyVersion);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not encrypt invitation delivery payload", exception);
        }
    }

    public String decrypt(byte[] payload, String associatedData, String expectedKeyVersion) {
        SecretKeySpec key = decryptionKeys.get(expectedKeyVersion);
        if (key == null) {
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

    private SecretKeySpec decodeKey(String encodedKey) {
        try {
            byte[] decoded = Base64.getDecoder().decode(encodedKey);
            if (decoded.length != 32) {
                throw new IllegalArgumentException("AES-256 key must decode to 32 bytes");
            }
            return new SecretKeySpec(decoded, "AES");
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Invalid invitation delivery encryption key configuration", exception);
        }
    }

    public record EncryptedPayload(byte[] ciphertext, String keyVersion) {
    }
}
