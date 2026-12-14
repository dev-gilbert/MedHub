package rw.medhub.platform.invitation;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Distributed invitation acceptance throttling. The client address is stored
 * only as an HMAC fingerprint; raw IP addresses and invitation tokens are not
 * persisted by the rate-limit subsystem.
 */
@Service
public class InvitationRateLimitService {

    private final JdbcTemplate jdbcTemplate;
    private final byte[] hmacSecret;
    private final int windowSeconds;
    private final int ipLimit;
    private final int tokenLimit;

    public InvitationRateLimitService(
            JdbcTemplate jdbcTemplate,
            @Value("${medhub.security.invitation-rate-limit-hmac-secret:local-development-only-change-me}")
                    String hmacSecret,
            @Value("${medhub.security.invitation-rate-limit-window-seconds:900}") int windowSeconds,
            @Value("${medhub.security.invitation-rate-limit-ip-limit:30}") int ipLimit,
            @Value("${medhub.security.invitation-rate-limit-token-limit:5}") int tokenLimit) {
        this.jdbcTemplate = jdbcTemplate;
        if (!StringUtils.hasText(hmacSecret) || hmacSecret.length() < 32) {
            throw new IllegalArgumentException("Invitation rate-limit HMAC secret must contain at least 32 characters");
        }
        if (windowSeconds < 1 || windowSeconds > 86400 || ipLimit < 1 || tokenLimit < 1) {
            throw new IllegalArgumentException("Invitation rate-limit configuration is invalid");
        }
        this.hmacSecret = hmacSecret.getBytes(StandardCharsets.UTF_8);
        this.windowSeconds = windowSeconds;
        this.ipLimit = ipLimit;
        this.tokenLimit = tokenLimit;
    }

    public boolean allow(String remoteAddress, String tokenHash) {
        if (!StringUtils.hasText(remoteAddress)
                || tokenHash == null
                || !tokenHash.matches("^[0-9a-f]{64}$")) {
            return false;
        }

        String ipFingerprint = hmac(remoteAddress);
        Boolean allowed = jdbcTemplate.queryForObject("""
                select medhub_consume_invitation_rate_limit(?, ?, ?, ?, ?)
                """, Boolean.class, ipFingerprint, tokenHash, windowSeconds, ipLimit, tokenLimit);
        return Boolean.TRUE.equals(allowed);
    }

    private String hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not fingerprint invitation client address", exception);
        }
    }
}
