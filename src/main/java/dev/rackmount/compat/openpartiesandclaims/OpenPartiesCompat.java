package dev.rackmount.compat.openpartiesandclaims;

import dev.rackmount.Rackmount;
import dev.rackmount.security.TeamProvider;
import dev.rackmount.security.TeamRef;
import dev.rackmount.security.Teams;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import xaero.pac.common.parties.party.member.api.IPartyMemberAPI;
import xaero.pac.common.server.api.OpenPACServerAPI;
import xaero.pac.common.server.parties.party.api.IServerPartyAPI;

/**
 * Open Parties and Claims compat (Phase 21, CLAUDE.md rule 7). Only class-loaded when the mod is
 * present: {@link Rackmount} calls {@link #init} behind a {@code ModList} check, and nothing else
 * names a class of this package. A player's team is the party they are a member of.
 */
public final class OpenPartiesCompat implements TeamProvider {

    public static final String MOD_ID = "openpartiesandclaims";

    OpenPartiesCompat() {
    }

    public static void init(IEventBus modBus) {
        Teams.register(new OpenPartiesCompat());
        modBus.addListener((RegisterGameTestsEvent event) -> event.register(OpenPartiesGameTests.class));
    }

    @Override
    public String id() {
        return MOD_ID;
    }

    @Override
    public Optional<TeamRef> teamOf(MinecraftServer server, UUID player) {
        IServerPartyAPI party = OpenPACServerAPI.get(server).getPartyManager().getPartyByMember(player);
        return party == null ? Optional.empty() : Optional.of(new TeamRef(MOD_ID, party.getId(), party.getDefaultName()));
    }

    @Override
    public Set<UUID> members(MinecraftServer server, UUID team) {
        IServerPartyAPI party = OpenPACServerAPI.get(server).getPartyManager().getPartyById(team);
        return party == null ? Set.of() : party.getMemberInfoStream().map(IPartyMemberAPI::getUUID).collect(Collectors.toUnmodifiableSet());
    }
}
