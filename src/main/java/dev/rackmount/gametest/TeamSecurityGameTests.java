package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.content.item.TeamAccessCardItem;
import dev.rackmount.core.security.Permission;
import dev.rackmount.core.security.SecurityPolicy;
import dev.rackmount.security.TeamProvider;
import dev.rackmount.security.TeamRef;
import dev.rackmount.security.TeamWatch;
import dev.rackmount.security.Teams;
import dev.rackmount.world.SecurityMemory;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 21 acceptance tests (DESIGN.md §15), with a stand-in team mod so they run without FTB
 * Teams or Open Parties and Claims: a Team Access Card gives every current member of its team its
 * permissions (adding to their own cards), leaving the team takes them away at once, BUILD of placed
 * blocks follows team changes ({@link TeamWatch}), binding and clearing cards, and saving team
 * grants. {@link #providerFollowsTeams} is shared with the real team mods' tests.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TeamSecurityGameTests {

    private TeamSecurityGameTests() {
    }

    /** A stand-in team mod: teams are what the tests say. Registered once, for the whole test run. */
    public static final class FakeTeams implements TeamProvider {
        public static final String ID = "rackmount_test_teams";
        private static final FakeTeams INSTANCE = new FakeTeams();
        private static boolean registered;
        private final Map<UUID, UUID> teamOf = new HashMap<>();

        static synchronized FakeTeams get() {
            if (!registered) {
                Teams.registerForTest(INSTANCE);
                registered = true;
            }
            return INSTANCE;
        }

        void join(ServerPlayer player, UUID team) {
            teamOf.put(player.getUUID(), team);
        }

        void leave(ServerPlayer player) {
            teamOf.remove(player.getUUID());
        }

        TeamRef ref(UUID team) {
            return new TeamRef(ID, team, "Team " + team.getLeastSignificantBits());
        }

        @Override
        public String id() {
            return ID;
        }

        @Override
        public Optional<TeamRef> teamOf(MinecraftServer server, UUID player) {
            return Optional.ofNullable(teamOf.get(player)).map(this::ref);
        }

        @Override
        public Set<UUID> members(MinecraftServer server, UUID team) {
            Set<UUID> out = new HashSet<>();
            teamOf.forEach((player, t) -> {
                if (t.equals(team)) {
                    out.add(player);
                }
            });
            return out;
        }
    }

    private static ItemStack teamCard(TeamRef team, Permission... permissions) {
        return TeamAccessCardItem.bound(RackmountItems.TEAM_ACCESS_CARD.get(), team, Permission.mask(permissions));
    }

    private static boolean allows(GameTestHelper h, ServerPlayer p, Permission permission) {
        return SecurityGameTests.manager(h).allows(p, h.absolutePos(SecurityGameTests.TERMINAL), permission);
    }

    private static void expect(GameTestHelper h, ServerPlayer p, String who, Permission... allowed) {
        int mask = Permission.mask(allowed);
        for (Permission perm : Permission.values()) {
            boolean want = (mask & perm.bit()) != 0;
            if (allows(h, p, perm) != want) {
                throw new GameTestAssertException(who + " " + perm + ": " + !want + ", expected " + want);
            }
        }
    }

    @GameTest(template = "empty", batch = "teams21", timeoutTicks = 400)
    public static void teamCardGivesCurrentMembersItsPermissions(GameTestHelper h) {
        FakeTeams teams = FakeTeams.get();
        UUID red = UUID.randomUUID();
        SecurityGameTests.build(h, true);
        ServerPlayer owner = SecurityGameTests.player(h);
        ServerPlayer member = SecurityGameTests.player(h);
        ServerPlayer stranger = SecurityGameTests.player(h);
        h.startSequence()
                .thenExecute(() -> {
                    SecurityGameTests.security(h).setOwner(SecurityGameTests.holder(owner));
                    teams.join(member, red);
                    SecurityGameTests.security(h).slots().setItem(0, teamCard(teams.ref(red), Permission.VIEW, Permission.INSERT));
                    // The member's own Access Card adds to the team's.
                    SecurityGameTests.security(h).slots().setItem(1, AccessCardItem.bound(RackmountItems.ACCESS_CARD.get(),
                            SecurityGameTests.holder(member), Permission.mask(Permission.EXTRACT)));
                })
                .thenWaitUntil(() -> SecurityGameTests.ready(h))
                .thenExecute(() -> {
                    expect(h, member, "member", Permission.VIEW, Permission.INSERT, Permission.EXTRACT);
                    expect(h, stranger, "stranger");
                    expect(h, owner, "owner", Permission.values());
                    // Joining counts at once...
                    teams.join(stranger, red);
                    expect(h, stranger, "stranger after joining", Permission.VIEW, Permission.INSERT);
                    // ...and so does leaving: only the member's own card is left.
                    teams.leave(member);
                    expect(h, member, "member after leaving", Permission.EXTRACT);
                    // Another team's card does nothing for red.
                    UUID blue = UUID.randomUUID();
                    SecurityGameTests.security(h).slots().setItem(0, teamCard(teams.ref(blue), Permission.values()));
                    expect(h, stranger, "red member with a blue card");
                    teams.leave(stranger);
                    SecurityGameTests.remove(h, owner, member, stranger);
                })
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "teams21", timeoutTicks = 600)
    public static void teamBuildFollowsMembership(GameTestHelper h) {
        FakeTeams teams = FakeTeams.get();
        UUID red = UUID.randomUUID();
        SecurityGameTests.build(h, true);
        ServerPlayer owner = SecurityGameTests.player(h);
        ServerPlayer member = SecurityGameTests.player(h);
        BlockPos rack = new BlockPos(5, 1, 1);
        h.startSequence()
                .thenExecute(() -> {
                    SecurityGameTests.security(h).setOwner(SecurityGameTests.holder(owner));
                    teams.join(member, red);
                    SecurityGameTests.security(h).slots().setItem(0, teamCard(teams.ref(red), Permission.BUILD));
                })
                .thenWaitUntil(() -> SecurityGameTests.ready(h))
                .thenExecute(() -> {
                    SecurityGameTests.place(h, rack, RackmountBlocks.LOAD_BANK_RACK.get(), member);
                    TeamWatch.check(h.getLevel().getServer()); // the watch's first look: nothing to compare with
                })
                .thenWaitUntil(() -> h.assertBlockProperty(rack, RackStatus.PROPERTY, RackStatus.ONLINE))
                .thenExecute(() -> {
                    teams.leave(member);
                    TeamWatch.check(h.getLevel().getServer());
                })
                .thenWaitUntil(() -> SecurityGameTests.disconnected(h, rack))
                .thenExecute(() -> {
                    teams.join(member, red);
                    TeamWatch.check(h.getLevel().getServer());
                })
                .thenWaitUntil(() -> h.assertBlockProperty(rack, RackStatus.PROPERTY, RackStatus.ONLINE))
                .thenExecute(() -> {
                    teams.leave(member);
                    SecurityGameTests.remove(h, owner, member);
                })
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "teams21")
    public static void teamCardsBindAndClear(GameTestHelper h) {
        FakeTeams teams = FakeTeams.get();
        UUID red = UUID.randomUUID();
        ServerPlayer member = SecurityGameTests.player(h);
        ServerPlayer loner = SecurityGameTests.player(h);
        ServerPlayer outsider = SecurityGameTests.player(h);
        teams.join(member, red);
        teams.join(outsider, UUID.randomUUID());
        // A player in no team cannot bind one.
        ItemStack blank = new ItemStack(RackmountItems.TEAM_ACCESS_CARD.get());
        TeamAccessCardItem.use(loner, blank);
        h.assertTrue(TeamAccessCardItem.team(blank).isEmpty(), "a player in no team bound a card");
        // A member binds one card off a stack of three, with the default permissions.
        ItemStack stack = new ItemStack(RackmountItems.TEAM_ACCESS_CARD.get(), 3);
        member.getInventory().setItem(0, stack);
        TeamAccessCardItem.use(member, stack);
        h.assertTrue(stack.getCount() == 2 && TeamAccessCardItem.team(stack).isEmpty(), "the stack itself was bound");
        ItemStack bound = member.getInventory().items.stream()
                .filter(s -> TeamAccessCardItem.team(s).isPresent()).findFirst().orElseThrow(
                        () -> new GameTestAssertException("no bound card in the inventory"));
        h.assertTrue(bound.getCount() == 1, "bound " + bound.getCount() + " cards");
        h.assertTrue(TeamAccessCardItem.team(bound).get().key().equals(teams.ref(red).key()), "bound to the wrong team");
        h.assertTrue(AccessCardItem.permissions(bound) == AccessCardItem.DEFAULT_PERMISSIONS, "not the default permissions");
        // Only a member of its team can clear it.
        outsider.setShiftKeyDown(true);
        TeamAccessCardItem.use(outsider, bound);
        h.assertTrue(TeamAccessCardItem.team(bound).isPresent(), "an outsider cleared the card");
        member.setShiftKeyDown(true);
        TeamAccessCardItem.use(member, bound);
        h.assertTrue(TeamAccessCardItem.team(bound).isEmpty() && !bound.has(RackmountDataComponents.CARD_PERMISSIONS.get()),
                "the member could not clear the card");
        teams.leave(member);
        teams.leave(outsider);
        SecurityGameTests.remove(h, member, loner, outsider);
        h.succeed();
    }

    @GameTest(template = "empty", batch = "teams21")
    public static void rackTakesBoundTeamCardsAndTeamGrantsAreSaved(GameTestHelper h) {
        FakeTeams teams = FakeTeams.get();
        TeamRef red = teams.ref(UUID.randomUUID());
        h.setBlock(SecurityGameTests.CONTROLLER.east(), RackmountBlocks.SECURITY_RACK.get());
        var rack = (dev.rackmount.content.blockentity.SecurityRackBlockEntity) h.getBlockEntity(SecurityGameTests.CONTROLLER.east());
        h.assertFalse(rack.slots().canPlaceItem(0, new ItemStack(RackmountItems.TEAM_ACCESS_CARD.get())), "took a blank team card");
        ItemStack card = teamCard(red, Permission.VIEW);
        h.assertTrue(rack.slots().canPlaceItem(0, card), "refused a bound team card");
        rack.slots().setItem(0, card);
        rack.toggle(0, Permission.CRAFT); // the rack screen's toggles work on team cards too
        SecurityPolicy policy = rack.policy();
        h.assertTrue(policy.teamGrants().equals(Map.of(red.key(), Permission.mask(Permission.VIEW, Permission.CRAFT))),
                "team grants " + policy.teamGrants());
        // Saved with the rack, and in the rules a Controller remembers for an unloaded rack.
        var registries = h.getLevel().registryAccess();
        CompoundTag tag = rack.saveWithFullMetadata(registries);
        var loaded = (dev.rackmount.content.blockentity.SecurityRackBlockEntity) net.minecraft.world.level.block.entity.BlockEntity
                .loadStatic(rack.getBlockPos(), rack.getBlockState(), tag, registries);
        h.assertTrue(loaded != null && loaded.policy().teamGrants().equals(policy.teamGrants()), "team card lost on save");
        SecurityMemory memory = new SecurityMemory();
        memory.remember(BlockPos.ZERO, new BlockPos(1, 2, 3), 7, policy);
        SecurityMemory back = SecurityMemory.load(memory.save(new CompoundTag(), registries), registries);
        h.assertTrue(back.get(BlockPos.ZERO).map(e -> e.policy().teamGrants().equals(policy.teamGrants())).orElse(false),
                "team grants lost in the remembered rules");
        h.succeed();
    }

    /**
     * For the real team mods' tests: with {@code provider}, {@code member} put in a team by {@code
     * join} counts as in it (key, members, the card they bind, permissions on a secured network) and
     * no longer after {@code leave}; {@code loner} (in no team, or only a one-person team) never is.
     */
    public static void providerFollowsTeams(GameTestHelper h, TeamProvider provider, Consumer<ServerPlayer[]> join,
            Consumer<ServerPlayer[]> leave) {
        SecurityGameTests.build(h, true);
        ServerPlayer owner = SecurityGameTests.player(h);
        ServerPlayer member = SecurityGameTests.player(h);
        ServerPlayer loner = SecurityGameTests.player(h);
        MinecraftServer server = h.getLevel().getServer();
        ServerPlayer[] pair = {owner, member};
        TeamRef[] team = new TeamRef[1];
        h.startSequence()
                .thenExecute(() -> {
                    SecurityGameTests.security(h).setOwner(SecurityGameTests.holder(loner)); // owner of the rack is the loner
                    h.assertTrue(provider.teamOf(server, member.getUUID()).isEmpty(), "in a team before joining one");
                    join.accept(pair);
                    team[0] = provider.teamOf(server, member.getUUID()).orElseThrow(
                            () -> new GameTestAssertException("the member is in no team after joining"));
                    h.assertTrue(provider.teamOf(server, owner.getUUID()).map(TeamRef::key).equals(Optional.of(team[0].key())),
                            "the team's owner is in another team");
                    h.assertTrue(provider.members(server, team[0].id()).equals(Set.of(owner.getUUID(), member.getUUID())),
                            "members " + provider.members(server, team[0].id()));
                    h.assertTrue(provider.teamOf(server, loner.getUUID()).isEmpty(), "a loner is in a team");
                    h.assertTrue(Teams.keysOf(server, member.getUUID()).contains(team[0].key()), "Teams does not see the team");
                    // The member binds a card to the team; in the rack it gives the team VIEW + INSERT.
                    ItemStack card = new ItemStack(RackmountItems.TEAM_ACCESS_CARD.get());
                    TeamAccessCardItem.use(member, card);
                    h.assertTrue(TeamAccessCardItem.team(card).map(TeamRef::key).equals(Optional.of(team[0].key())),
                            "the card is not bound to the member's team");
                    card.set(RackmountDataComponents.CARD_PERMISSIONS.get(), Permission.mask(Permission.VIEW, Permission.INSERT));
                    SecurityGameTests.security(h).slots().setItem(0, card);
                })
                .thenWaitUntil(() -> SecurityGameTests.ready(h))
                .thenExecute(() -> {
                    expect(h, member, "member", Permission.VIEW, Permission.INSERT);
                    expect(h, owner, "team owner", Permission.VIEW, Permission.INSERT);
                    leave.accept(pair);
                    h.assertTrue(provider.teamOf(server, member.getUUID()).isEmpty(), "still in the team after leaving");
                    h.assertFalse(provider.members(server, team[0].id()).contains(member.getUUID()), "still a member after leaving");
                    expect(h, member, "member after leaving");
                    SecurityGameTests.remove(h, owner, member, loner);
                })
                .thenSucceed();
    }
}
