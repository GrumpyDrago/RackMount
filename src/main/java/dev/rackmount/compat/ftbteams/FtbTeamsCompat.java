package dev.rackmount.compat.ftbteams;

import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import dev.ftb.mods.ftbteams.api.Team;
import dev.ftb.mods.ftbteams.api.TeamManager;
import dev.rackmount.Rackmount;
import dev.rackmount.security.TeamProvider;
import dev.rackmount.security.TeamRef;
import dev.rackmount.security.Teams;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

/**
 * FTB Teams compat (Phase 21, CLAUDE.md rule 7). Only class-loaded when FTB Teams is present:
 * {@link Rackmount} calls {@link #init} behind a {@code ModList} check, and nothing else names a
 * class of this package. Party teams count; every player's own one-person team does not.
 */
public final class FtbTeamsCompat implements TeamProvider {

    public static final String MOD_ID = "ftbteams";

    FtbTeamsCompat() {
    }

    public static void init(IEventBus modBus) {
        Teams.register(new FtbTeamsCompat());
        modBus.addListener((RegisterGameTestsEvent event) -> event.register(FtbTeamsGameTests.class));
    }

    @Override
    public String id() {
        return MOD_ID;
    }

    private static Optional<TeamManager> manager() {
        return FTBTeamsAPI.api().isManagerLoaded() ? Optional.of(FTBTeamsAPI.api().getManager()) : Optional.empty();
    }

    @Override
    public Optional<TeamRef> teamOf(MinecraftServer server, UUID player) {
        return manager().flatMap(m -> m.getTeamForPlayerID(player))
                .filter(Team::isPartyTeam)
                .map(team -> new TeamRef(MOD_ID, team.getId(), team.getName().getString()));
    }

    @Override
    public Set<UUID> members(MinecraftServer server, UUID team) {
        return manager().flatMap(m -> m.getTeamByID(team))
                .filter(Team::isPartyTeam)
                .map(t -> Set.copyOf(t.getMembers()))
                .orElse(Set.of());
    }
}
