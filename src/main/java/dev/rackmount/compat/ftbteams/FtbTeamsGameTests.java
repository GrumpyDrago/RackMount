package dev.rackmount.compat.ftbteams;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import dev.ftb.mods.ftbteams.api.Team;
import dev.ftb.mods.ftbteams.data.PartyTeam;
import dev.rackmount.gametest.TeamSecurityGameTests;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 21 with real FTB Teams parties: the provider sees party members (not one-person teams),
 * and Team Access Cards follow joining and leaving. Registered by {@link FtbTeamsCompat} only when
 * FTB Teams is present. Joining and leaving use FTB Teams' {@link PartyTeam} (its API has no join).
 */
@PrefixGameTestTemplate(false)
public final class FtbTeamsGameTests {

    private static final String NS = "rackmount";

    private FtbTeamsGameTests() {
    }

    @GameTest(templateNamespace = NS, template = "empty", batch = "ftbteams21", timeoutTicks = 400)
    public static void teamCardsFollowFtbParties(GameTestHelper h) {
        TeamSecurityGameTests.providerFollowsTeams(h, new FtbTeamsCompat(), pair -> {
            try {
                Team party = FTBTeamsAPI.api().getManager().createPartyTeam(pair[0],
                        "Rackmount " + UUID.randomUUID().toString().substring(0, 8), null, null);
                ((PartyTeam) party).join(pair[1]);
            } catch (CommandSyntaxException e) {
                throw new GameTestAssertException("could not make an FTB Teams party: " + e.getMessage());
            }
        }, pair -> {
            try {
                PartyTeam party = (PartyTeam) FTBTeamsAPI.api().getManager().getTeamForPlayerID(pair[1].getUUID()).orElseThrow();
                party.leave(pair[1].getUUID());
            } catch (CommandSyntaxException e) {
                throw new GameTestAssertException("could not leave the FTB Teams party: " + e.getMessage());
            }
        });
    }
}
