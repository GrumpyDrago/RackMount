package dev.rackmount.core.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SecurityPolicyTest {

    private static final UUID OWNER = new UUID(1, 1);
    private static final UUID ALICE = new UUID(2, 2);
    private static final UUID BOB = new UUID(3, 3);
    private static final UUID NOBODY = new UUID(4, 4);

    private static SecurityPolicy policy() {
        return SecurityPolicy.secured(Optional.of(OWNER), List.of(
                Map.entry(ALICE, Permission.mask(Permission.VIEW, Permission.INSERT)),
                Map.entry(ALICE, Permission.mask(Permission.EXTRACT)), // a second card adds up
                Map.entry(BOB, Permission.mask(Permission.BUILD))));
    }

    /** The full matrix: player x permission. */
    @Test
    void permissionMatrix() {
        SecurityPolicy p = policy();
        for (Permission perm : Permission.values()) {
            assertTrue(p.allows(OWNER, perm), "owner " + perm);
            assertEquals(perm == Permission.VIEW || perm == Permission.INSERT || perm == Permission.EXTRACT,
                    p.allows(ALICE, perm), "alice " + perm);
            assertEquals(perm == Permission.BUILD, p.allows(BOB, perm), "bob " + perm);
            assertFalse(p.allows(NOBODY, perm), "nobody " + perm);
            assertFalse(p.allows(null, perm), "no player " + perm);
            assertTrue(SecurityPolicy.OPEN.allows(NOBODY, perm), "open " + perm);
        }
    }

    @Test
    void securedWithoutOwnerOnlyHonoursCards() {
        SecurityPolicy p = SecurityPolicy.secured(Optional.empty(), List.of(Map.entry(ALICE, Permission.ALL)));
        assertTrue(p.allows(ALICE, Permission.CONFIGURE));
        assertFalse(p.allows(OWNER, Permission.VIEW));
        assertFalse(p.isOwner(OWNER));
    }

    @Test
    void unknownBitsAreIgnored() {
        SecurityPolicy p = SecurityPolicy.secured(Optional.of(OWNER), List.of(Map.entry(ALICE, -1)));
        for (Permission perm : Permission.values()) {
            assertTrue(p.allows(ALICE, perm));
        }
        assertEquals(Permission.ALL, p.grants().get(ALICE));
    }

    @Test
    void masks() {
        assertEquals(0b111111, Permission.ALL);
        assertEquals(Permission.BUILD.bit() | Permission.VIEW.bit(), Permission.mask(Permission.VIEW, Permission.BUILD));
    }

    // ---- team cards (Phase 21) -------------------------------------------------------------------

    private static final String RED = "ftbteams:00000000-0000-0001-0000-000000000001";
    private static final String BLUE = "openpartiesandclaims:00000000-0000-0002-0000-000000000002";

    private static SecurityPolicy teamPolicy() {
        return SecurityPolicy.secured(Optional.of(OWNER),
                List.of(Map.entry(ALICE, Permission.mask(Permission.VIEW))),
                List.of(Map.entry(RED, Permission.mask(Permission.INSERT)),
                        Map.entry(RED, Permission.mask(Permission.CRAFT)), // a second card for the team adds up
                        Map.entry(BLUE, Permission.mask(Permission.BUILD))));
    }

    @Test
    void teamCardsGrantTheirMembers() {
        SecurityPolicy p = teamPolicy();
        assertEquals(Permission.mask(Permission.INSERT, Permission.CRAFT), p.teamGrants().get(RED));
        for (Permission perm : Permission.values()) {
            // Alice in RED: her own card plus RED's.
            assertEquals(perm == Permission.VIEW || perm == Permission.INSERT || perm == Permission.CRAFT,
                    p.allows(ALICE, Set.of(RED), perm), "alice in red " + perm);
            // Bob in both teams: their union.
            assertEquals(perm == Permission.INSERT || perm == Permission.CRAFT || perm == Permission.BUILD,
                    p.allows(BOB, Set.of(RED, BLUE), perm), "bob in red and blue " + perm);
            // Left every team: nothing.
            assertFalse(p.allows(BOB, Set.of(), perm), "bob in no team " + perm);
            // A team with no card, or the same id from another team mod, gives nothing.
            assertFalse(p.allows(BOB, Set.of("ftbteams:00000000-0000-0002-0000-000000000002"), perm), "other mod's key " + perm);
            assertFalse(p.allows(null, Set.of(RED), perm), "no player " + perm);
            assertTrue(p.allows(OWNER, Set.of(), perm), "owner " + perm);
            assertTrue(SecurityPolicy.OPEN.allows(NOBODY, Set.of(), perm), "open " + perm);
        }
    }

    @Test
    void teamCardBitsAreMasked() {
        SecurityPolicy p = SecurityPolicy.secured(Optional.empty(), List.of(), List.of(Map.entry(RED, -1)));
        assertEquals(Permission.ALL, p.teamGrants().get(RED));
    }
}
