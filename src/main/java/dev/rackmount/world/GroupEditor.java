package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.storage.ItemKey;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

/**
 * Edits the machine groups of one network (DESIGN.md §7.5), for the Controller screen and the
 * Network Tool. Main thread only. Every edit is checked before it is saved: members must be Machine
 * Racks of this network and in no other group, a Parallel group takes one server type, a Chain may
 * not form a cycle, and a group has at most {@code maxGroupSize} members. An edit that breaks a
 * rule is refused with a message; nothing changes.
 */
public final class GroupEditor {

    /** Colors players cycle through (RGB). */
    private static final int[] COLORS = {0x3C8DDE, 0xDE5B3C, 0x4CB050, 0xE0B43A, 0x9B59B6, 0x1ABC9C, 0xE67E22, 0x95A5A6};

    private final ServerLevel level;
    private final NetworkKey key;
    private final MachineGroups groups;

    public GroupEditor(ServerLevel level, NetworkKey key) {
        this.level = level;
        this.key = key;
        this.groups = MachineGroups.get(level.getServer());
    }

    public NetworkKey key() {
        return key;
    }

    /** Whether {@code pos} is a Machine Rack of this network. */
    public boolean isMember(BlockPos pos) {
        return level.getBlockEntity(pos) instanceof MachineRackBlockEntity
                && NetworkManager.get(level).keyAt(pos).map(key::equals).orElse(false);
    }

    private ResourceLocation type(BlockPos pos) {
        return MachineWork.typeAt(level, pos);
    }

    public MachineGroup<BlockPos, ItemKey> create(String name, MachineGroup.Mode mode) {
        int n = groups.groups(key).size();
        return groups.create(key, name.isBlank() ? "Group " + (n + 1) : name, COLORS[n % COLORS.length], mode);
    }

    public void delete(int id) {
        groups.remove(key, id);
    }

    public Optional<Component> rename(int id, String name) {
        return update(id, g -> g.withName(name));
    }

    public Optional<Component> cycleColor(int id) {
        return update(id, g -> {
            int at = 0;
            for (int i = 0; i < COLORS.length; i++) {
                if (COLORS[i] == g.color()) {
                    at = i;
                }
            }
            return g.withColor(COLORS[(at + 1) % COLORS.length]);
        });
    }

    public Optional<Component> setMode(int id, MachineGroup.Mode mode) {
        return update(id, g -> g.withMode(mode));
    }

    public Optional<Component> addMember(int id, BlockPos rack) {
        if (!isMember(rack)) {
            return Optional.of(Component.translatable("message.rackmount.group.not_member"));
        }
        return update(id, g -> g.withMember(rack.immutable()));
    }

    public Optional<Component> removeMember(BlockPos rack) {
        groups.removeMember(key, rack.immutable());
        return Optional.empty();
    }

    public Optional<Component> addEdge(int id, BlockPos from, BlockPos to) {
        if (!isMember(from) || !isMember(to)) {
            return Optional.of(Component.translatable("message.rackmount.group.not_member"));
        }
        if (from.equals(to)) {
            return Optional.of(Component.translatable("message.rackmount.group.self_edge"));
        }
        return update(id, g -> g.withEdge(from.immutable(), to.immutable(),
                g.edgesFrom(from).stream().filter(e -> e.to().equals(to)).findFirst()
                        .flatMap(MachineGroup.Edge::filter)));
    }

    public Optional<Component> removeEdge(int id, BlockPos from, BlockPos to) {
        return update(id, g -> g.withoutEdge(from, to));
    }

    public Optional<Component> setFilter(int id, BlockPos from, BlockPos to, Optional<ItemKey> filter) {
        return update(id, g -> g.edgesFrom(from).stream().anyMatch(e -> e.to().equals(to))
                ? g.withEdge(from, to, filter) : g);
    }

    /**
     * Network Tool: links {@code from} to {@code to}. If {@code from} is in a Chain, adds the edge;
     * in a Parallel group, {@code to} joins it; in no group, a new one is made: Parallel if both
     * racks run the same type, else a Chain with the edge.
     */
    public Optional<Component> link(BlockPos from, BlockPos to) {
        if (!isMember(from) || !isMember(to)) {
            return Optional.of(Component.translatable("message.rackmount.group.not_member"));
        }
        if (from.equals(to)) {
            return Optional.of(Component.translatable("message.rackmount.group.self_edge"));
        }
        Optional<MachineGroup<BlockPos, ItemKey>> g = groups.groupOf(key, from);
        Optional<MachineGroup<BlockPos, ItemKey>> other = groups.groupOf(key, to);
        if (other.isPresent() && (g.isEmpty() || other.get().id() != g.get().id())) {
            return Optional.of(Component.translatable("message.rackmount.group.in_other_group"));
        }
        if (g.isEmpty()) {
            ResourceLocation a = type(from);
            boolean same = a != null && dev.rackmount.data.ServerType.parallelKey(a).equals(dev.rackmount.data.ServerType.parallelKey(type(to)));
            MachineGroup<BlockPos, ItemKey> created = create("", same ? MachineGroup.Mode.PARALLEL : MachineGroup.Mode.CHAIN);
            Optional<Component> error = same
                    ? update(created.id(), x -> x.withMember(from.immutable()).withMember(to.immutable()))
                    : update(created.id(), x -> x.withEdge(from.immutable(), to.immutable(), Optional.empty()));
            if (error.isPresent()) {
                groups.remove(key, created.id());
            }
            return error;
        }
        int id = g.get().id();
        return g.get().mode() == MachineGroup.Mode.CHAIN ? addEdge(id, from, to) : addMember(id, to);
    }

    private Optional<Component> update(int id, java.util.function.UnaryOperator<MachineGroup<BlockPos, ItemKey>> change) {
        Optional<MachineGroup<BlockPos, ItemKey>> current = groups.group(key, id);
        if (current.isEmpty()) {
            return Optional.of(Component.translatable("message.rackmount.group.gone"));
        }
        MachineGroup<BlockPos, ItemKey> next = change.apply(current.get());
        for (BlockPos m : next.members()) {
            Optional<MachineGroup<BlockPos, ItemKey>> other = groups.groupOf(key, m);
            if (other.isPresent() && other.get().id() != id) {
                return Optional.of(Component.translatable("message.rackmount.group.in_other_group"));
            }
        }
        Set<MachineGroup.Problem> problems = next.problems(p -> dev.rackmount.data.ServerType.parallelKey(type(p)), RackmountConfig.MAX_GROUP_SIZE.get());
        if (!problems.isEmpty()) {
            MachineGroup.Problem p = problems.iterator().next();
            return Optional.of(Component.translatable("message.rackmount.group.problem."
                    + p.name().toLowerCase(java.util.Locale.ROOT), RackmountConfig.MAX_GROUP_SIZE.get()));
        }
        groups.put(key, next);
        return Optional.empty();
    }
}
