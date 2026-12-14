package rw.medhub.platform.invitation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class InvitationTokenServiceTest {

    private final InvitationTokenService tokens = new InvitationTokenService();

    @Test
    void generatesUniqueUrlSafeTokensAndStoresOnlyOneWayHash() {
        String first = tokens.generateToken();
        String second = tokens.generateToken();

        assertNotEquals(first, second);
        assertTrue(first.matches("[A-Za-z0-9_-]{43}"));
        String hash = tokens.hashToken(first);
        assertEquals(64, hash.length());
        assertTrue(tokens.matches(first, hash));
        assertFalse(tokens.matches(second, hash));
    }
}
