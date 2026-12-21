package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.data.ServerType;
import dev.rackmount.packet.GroupEditPayload;
import dev.rackmount.packet.GroupsPayload;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.GroupEditor;
import dev.rackmount.world.MachineGroups;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The Controller screen (DESIGN.md §7.5): a network summary and its machine groups. Players create
 * and delete groups, rename them, switch Parallel/Chain, add and remove members and Chain edges, and
 * set an edge's filter to the item on their cursor. The Network Tool links racks too (same rules,
 * {@link GroupEditor}). The server sends the groups when the screen opens and whenever they change.
 */
public final class ControllerMenu extends AbstractContainerMenu {

    /** Ticks between refreshes even when the groups did not change (server types in racks may have). */
    private static final int REFRESH_TICKS = 20;

    private final ContainerLevelAccess access;
    // Server side.
    private final ServerLevel level;
    private final BlockPos controller;
    private final NetworkKey key;
    private int sentVersion = -1;
    private int ticks;
    // Client side: the last list received.
    private GroupsPayload view;

    /** Server side. */
    public ControllerMenu(int containerId, Inventory inventory, ServerLevel level, BlockPos controller, NetworkKey key) {
        super(RackmountMenus.CONTROLLER.get(), containerId);
        this.access = ContainerLevelAccess.create(level, controller);
        this.level = level;
        this.controller = controller.immutable();
        this.key = key;
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 48, 174);
    }

    /** Client side, from the open-screen packet. */
    public static ControllerMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        return new ControllerMenu(containerId, inventory);
    }

    private ControllerMenu(int containerId, Inventory inventory) {
        super(RackmountMenus.CONTROLLER.get(), containerId);
        this.access = ContainerLevelAccess.NULL;
        this.level = null;
        this.controller = null;
        this.key = null;
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 48, 174);
    }

    /** Client: the latest groups, or null before the first packet. */
    public GroupsPayload view() {
        return view;
    }

    public void applyView(GroupsPayload payload) {
        this.view = payload;
    }

    // ---- server ----------------------------------------------------------------------------------

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (level == null) {
            return;
        }
        int version = MachineGroups.get(level.getServer()).version();
        if (version != sentVersion || ++ticks >= REFRESH_TICKS) {
            sentVersion = version;
            ticks = 0;
            for (Player p : level.players()) {
                if (p.containerMenu == this && p instanceof ServerPlayer sp) {
                    PacketDistributor.sendToPlayer(sp, build());
                }
            }
        }
    }

    private GroupsPayload build() {
        NetworkManager manager = NetworkManager.get(level);
        List<Component> summary = new ArrayList<>();
        manager.networkAt(controller).ifPresent(n -> {
            var ports = manager.ports(n);
            summary.add(Component.translatable("gui.rackmount.controller.summary", n.topology().size(),
                    ports.used(), ports.capacity()));
        });
        manager.power(controller).ifPresent(p -> {
            summary.add(Component.translatable("gui.rackmount.controller.power", fe(p.stored()), fe(p.capacity()), fe(p.draw())));
            Component warning = dev.rackmount.content.PowerMessages.warning(dev.rackmount.core.power.PowerWarning.of(p));
            summary.add(warning != null ? warning : Component.translatable("gui.rackmount.controller.input", fe(p.inputRate())));
        });
        List<GroupsPayload.Group> groups = new ArrayList<>();
        Set<BlockPos> grouped = new HashSet<>();
        GroupEditor editor = new GroupEditor(level, key);
        for (MachineGroup<BlockPos, ItemKey> g : MachineGroups.get(level.getServer()).groups(key)) {
            List<GroupsPayload.Rack> members = new ArrayList<>();
            for (BlockPos m : g.members()) {
                members.add(rack(m));
                grouped.add(m);
            }
            List<GroupsPayload.Edge> edges = new ArrayList<>();
            for (MachineGroup.Edge<BlockPos, ItemKey> e : g.edges()) {
                edges.add(new GroupsPayload.Edge(e.from().asLong(), e.to().asLong(),
                        e.filter().map(f -> f.toStack(1)).orElse(ItemStack.EMPTY)));
            }
            var problems = g.problems(p -> level.getBlockEntity(p) instanceof MachineRackBlockEntity r
                    ? dev.rackmount.data.ServerType.parallelKey(r.typeId().orElse(null)) : null, dev.rackmount.config.RackmountConfig.MAX_GROUP_SIZE.get());
            String problem = problems.isEmpty() ? "" : "message.rackmount.group.problem."
                    + problems.iterator().next().name().toLowerCase(java.util.Locale.ROOT);
            if (problem.isEmpty() && g.members().stream().anyMatch(m -> !editor.isMember(m))) {
                problem = "message.rackmount.group.missing_member";
            }
            groups.add(new GroupsPayload.Group(g.id(), g.name(), g.color(), g.mode().ordinal(), members, edges, problem));
        }
        List<GroupsPayload.Rack> ungrouped = new ArrayList<>();
        manager.networkAt(controller).ifPresent(n -> {
            for (BlockPos pos : n.topology().positions(NodeKind.RACK)) {
                if (!grouped.contains(pos) && level.getBlockEntity(pos) instanceof MachineRackBlockEntity) {
                    ungrouped.add(rack(pos));
                }
            }
        });
        return new GroupsPayload(containerId, summary, groups, ungrouped);
    }

    private static String fe(long n) {
        return String.format(java.util.Locale.ROOT, "%,d", n);
    }

    private GroupsPayload.Rack rack(BlockPos pos) {
        ItemStack icon = level.getBlockEntity(pos) instanceof MachineRackBlockEntity r
                ? r.type().map(ServerType::item).map(ItemStack::new).orElse(ItemStack.EMPTY) : ItemStack.EMPTY;
        return new GroupsPayload.Rack(pos.asLong(), icon);
    }

    /** Server: applies one edit from the screen. Errors go to the player's action bar. */
    public void edit(ServerPlayer player, GroupEditPayload p) {
        if (level == null || dev.rackmount.world.NetworkManager.get(level).denied(player, controller, dev.rackmount.core.security.Permission.CONFIGURE)) {
            return;
        }
        GroupEditor editor = new GroupEditor(level, key);
        BlockPos a = BlockPos.of(p.a());
        BlockPos b = BlockPos.of(p.b());
        Optional<Component> error = switch (p.action()) {
            case CREATE_PARALLEL -> {
                editor.create(p.text(), MachineGroup.Mode.PARALLEL);
                yield Optional.empty();
            }
            case CREATE_CHAIN -> {
                editor.create(p.text(), MachineGroup.Mode.CHAIN);
                yield Optional.empty();
            }
            case DELETE -> {
                editor.delete(p.group());
                yield Optional.empty();
            }
            case RENAME -> editor.rename(p.group(), p.text());
            case CYCLE_COLOR -> editor.cycleColor(p.group());
            case TOGGLE_MODE -> MachineGroups.get(level.getServer()).group(key, p.group())
                    .map(g -> editor.setMode(g.id(), g.mode() == MachineGroup.Mode.PARALLEL
                            ? MachineGroup.Mode.CHAIN : MachineGroup.Mode.PARALLEL))
                    .orElse(Optional.empty());
            case ADD_MEMBER -> editor.addMember(p.group(), a);
            case REMOVE_MEMBER -> editor.removeMember(a);
            case ADD_EDGE -> editor.addEdge(p.group(), a, b);
            case REMOVE_EDGE -> editor.removeEdge(p.group(), a, b);
            case SET_FILTER -> editor.setFilter(p.group(), a, b,
                    getCarried().isEmpty() ? Optional.empty() : Optional.of(ItemKey.of(getCarried())));
        };
        error.ifPresent(e -> player.displayClientMessage(e, true));
        sentVersion = -1; // refresh at once (also after a refused edit)
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        return stillValid(access, player, RackmountBlocks.CONTROLLER.get());
    }
}
