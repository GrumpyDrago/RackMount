package dev.rackmount.compat.openpartiesandclaims;

import dev.rackmount.gametest.TeamSecurityGameTests;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import xaero.pac.common.parties.party.member.PartyMemberRank;
import xaero.pac.common.server.api.OpenPACServerAPI;
import xaero.pac.common.server.parties.party.api.IServerPartyAPI;

/**
 * Phase 21 with real Open Parties and Claims parties: the provider sees party members, and Team
 * Access Cards follow joining and leaving. Registered by {@link OpenPartiesCompat} only when the mod
 * is present.
 */
@PrefixGameTestTemplate(false)
public final class OpenPartiesGameTests {

    private static final String NS = "rackmount";

    private OpenPartiesGameTests() {
    }

    @GameTest(templateNamespace = NS, template = "empty", batch = "opac21", timeoutTicks = 400)
    public static void teamCardsFollowOpenParties(GameTestHelper h) {
        TeamSecurityGameTests.providerFollowsTeams(h, new OpenPartiesCompat(), pair -> {
            var parties = OpenPACServerAPI.get(h.getLevel().getServer()).getPartyManager();
            IServerPartyAPI party = parties.createPartyForOwner(pair[0]);
            if (party == null) {
                throw new GameTestAssertException("could not make an Open Parties and Claims party");
            }
            party.addMember(pair[1].getUUID(), PartyMemberRank.MEMBER, pair[1].getGameProfile().getName());
        }, pair -> {
            var parties = OpenPACServerAPI.get(h.getLevel().getServer()).getPartyManager();
            parties.getPartyByOwner(pair[0].getUUID()).removeMember(pair[1].getUUID());
        });
    }
}
