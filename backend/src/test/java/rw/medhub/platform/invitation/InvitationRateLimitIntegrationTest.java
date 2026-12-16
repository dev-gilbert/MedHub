package rw.medhub.platform.invitation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class InvitationRateLimitIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InvitationRateLimitService rateLimitService;

    @Autowired
    private InvitationTokenService tokenService;

    @Test
    void tokenFingerprintIsThrottledAndRuntimeCannotReadRateLimitBuckets() {
        String tokenHash = tokenService.hashToken(tokenService.generateToken());

        for (int attempt = 0; attempt < 5; attempt++) {
            assertTrue(rateLimitService.allow("198.51.100.17", tokenHash));
        }
        assertFalse(rateLimitService.allow("198.51.100.17", tokenHash));

        assertThrows(DataAccessException.class, () ->
                jdbcTemplate.queryForList("select * from medhub_invitation_rate_limits"));
    }
}
