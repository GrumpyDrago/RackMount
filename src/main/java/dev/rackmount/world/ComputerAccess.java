package dev.rackmount.world;

import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.core.network.PortBudget;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.core.security.Permission;
import dev.rackmount.core.security.SecurityPolicy;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.data.ServerType;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * What a computer may do with a network through one of its blocks (DESIGN.md §12, CC: Tweaked): read
 * storage and status, request and cancel crafts, read and change a Machine Rack's settings. It names
 * no class of another mod, so it is tested without one; {@code compat/computercraft} turns it into
 * peripherals.
 *
 * <p>Main thread only (CLAUDE.md rule 1). Storage is read on the network's thread through
 * {@link RuntimeService#transfer}, whose answer comes back on the main thread (rule 2).
 *
 * <p><b>Security (§10):</b> a computer has no player. It acts as the player who placed the block it
 * is attached to; with a Security Rack on the network, a block whose placer is unknown may do
 * nothing. Reads need VIEW, crafts CRAFT, Machine Rack settings CONFIGURE.
 */
public final class ComputerAccess {

    /** A refused call; its message is shown to the computer. */
    public static final class Refused extends RuntimeException {
        public Refused(String message) {
            super(message, null, false, false);
        }
    }

    public record Status(boolean online, long energy, long energyCapacity, long draw, long portsUsed, long portsCapacity) {
        static final Status OFFLINE = new Status(false, 0, 0, 0, 0, 0);
    }

    /**
     * What a computer's craft request came to: a started job ({@code jobId} > 0), or why not
     * ({@code error}; with {@code missing} items when storage lacks them).
     */
    public record CraftResult(long jobId, String error, Map<ItemKey, Long> missing) {
        static CraftResult failed(String error) {
            return new CraftResult(0, error, Map.of());
        }
    }

    public record Machine(String status, double progress, Optional<ResourceLocation> type, boolean autoSleep,
                          Optional<Item> selected, List<Item> choices, Optional<MachineGroup<BlockPos, ItemKey>> group) {
    }

    private ComputerAccess() {
    }

    // ---- network ---------------------------------------------------------------------------------

    public static Status status(ServerLevel level, BlockPos pos) {
        NetworkManager manager = check(level, pos, Permission.VIEW);
        NetworkManager.Running r = manager.runningAt(pos, false);
        Optional<dev.rackmount.core.network.NetworkIndex.Network<BlockPos>> n = manager.networkAt(pos);
        if (r == null || n.isEmpty()) {
            return Status.OFFLINE;
        }
        PowerSnapshot<BlockPos> p = r.link.snapshot();
        PortBudget.Allocation<BlockPos> ports = manager.ports(n.get());
        return new Status(p.online(), p.stored(), p.capacity(), p.draw(), ports.used(), ports.capacity());
    }

    /** Every item in storage, most first. {@code done} or {@code failed} runs once, on the main thread. */
    public static void items(ServerLevel level, BlockPos pos, Consumer<List<Map.Entry<ItemKey, Long>>> done,
                             Consumer<String> failed) {
        NetworkManager.Running r = running(level, pos, Permission.VIEW);
        RuntimeService.get(level.getServer()).transfer(r.host,
                n -> n.accessibleItems().map(NetworkStorage::availableSnapshot).orElse(Map.of()),
                stock -> done.accept(sorted(stock)), () -> failed.accept("network is not running"));
    }

    /** Every fluid in storage (mB), most first. */
    public static void fluids(ServerLevel level, BlockPos pos, Consumer<List<Map.Entry<FluidKey, Long>>> done,
                              Consumer<String> failed) {
        NetworkManager.Running r = running(level, pos, Permission.VIEW);
        RuntimeService.get(level.getServer()).transfer(r.host,
                n -> n.accessibleFluids().map(NetworkStorage::availableSnapshot).orElse(Map.of()),
                stock -> done.accept(sorted(stock)), () -> failed.accept("network is not running"));
    }

    private static <K> List<Map.Entry<K, Long>> sorted(Map<K, Long> stock) {
        List<Map.Entry<K, Long>> out = new ArrayList<>(stock.entrySet());
        out.removeIf(e -> e.getValue() <= 0);
        out.sort(Map.Entry.<K, Long>comparingByValue().reversed());
        return out;
    }

    // ---- autocrafting ----------------------------------------------------------------------------

    /** What the network's patterns make, by item id. */
    public static List<ItemKey> craftables(ServerLevel level, BlockPos pos) {
        NetworkManager.Running r = running(level, pos, Permission.VIEW);
        List<ItemKey> out = new ArrayList<>(r.crafting.craftables());
        out.sort(Comparator.comparing((ItemKey k) -> BuiltInRegistries.ITEM.getKey(k.item()).toString())
                .thenComparing(k -> k.components().isEmpty() ? 0 : 1));
        return out;
    }

    /**
     * Plans {@code amount} of {@code item} and starts the job if everything is there. A craftable
     * variant without components is preferred. {@code done} runs once, on the main thread.
     */
    public static void craft(ServerLevel level, BlockPos pos, Item item, long amount, String requester,
                             Consumer<CraftResult> done) {
        NetworkManager.Running r = running(level, pos, Permission.CRAFT);
        if (amount < 1) {
            throw new Refused("amount must be at least 1");
        }
        ItemKey key = craftables(level, pos).stream().filter(k -> k.item() == item).findFirst()
                .orElse(ItemKey.of(new ItemStack(item)));
        r.crafting.computerCraft(level, key, amount, requester, done);
    }

    /** The network's crafting jobs, as a Terminal lists them. */
    public static List<NetworkAdmin.Job> jobs(ServerLevel level, BlockPos pos) {
        NetworkManager.Running r = running(level, pos, Permission.VIEW);
        return r.crafting.views(CraftingJobs.get(level.getServer()).jobs(r.key)).stream()
                .map(j -> new NetworkAdmin.Job(j.id(), j.target(), j.amount(), j.done(), j.total(),
                        j.status().name().toLowerCase(Locale.ROOT), j.requester()))
                .toList();
    }

    /** Cancels a job as a Terminal's Cancel does. False if there is no such job. */
    public static boolean cancel(ServerLevel level, BlockPos pos, long jobId) {
        NetworkManager.Running r = running(level, pos, Permission.CRAFT);
        return r.crafting.cancel(level, jobId);
    }

    // ---- Machine Racks -----------------------------------------------------------------------------

    public static Machine machine(ServerLevel level, BlockPos pos) {
        NetworkManager manager = check(level, pos, Permission.VIEW);
        MachineRackBlockEntity rack = rack(level, pos);
        Optional<MachineGroup<BlockPos, ItemKey>> group = manager.keyAt(pos)
                .flatMap(key -> MachineGroups.get(level.getServer()).groupOf(key, pos));
        return new Machine(rack.status().name().toLowerCase(Locale.ROOT), rack.progress() / 1000.0, rack.typeId(),
                rack.autoSleep(), Optional.ofNullable(rack.selected()), choices(level, rack), group);
    }

    public static void setAutoSleep(ServerLevel level, BlockPos pos, boolean autoSleep) {
        check(level, pos, Permission.CONFIGURE);
        rack(level, pos).setAutoSleep(autoSleep);
    }

    /** Chooses the output to make (null: the machine's default). It must be one the inputs can make. */
    public static void setSelected(ServerLevel level, BlockPos pos, Item item) {
        check(level, pos, Permission.CONFIGURE);
        MachineRackBlockEntity rack = rack(level, pos);
        if (item != null && !choices(level, rack).contains(item)) {
            throw new Refused("the inputs cannot make " + BuiltInRegistries.ITEM.getKey(item));
        }
        rack.setSelected(item);
    }

    private static List<Item> choices(ServerLevel level, MachineRackBlockEntity rack) {
        Optional<ServerType> type = rack.type();
        if (type.isEmpty()) {
            return List.of();
        }
        return MachineHandlers.get(type.get().handler())
                .map(h -> h.choices(type.get(), rack.inputs(), level)).orElse(List.of())
                .stream().map(ItemStack::getItem).distinct().toList();
    }

    private static MachineRackBlockEntity rack(ServerLevel level, BlockPos pos) {
        if (LoadedBlocks.blockEntity(level, pos) instanceof MachineRackBlockEntity rack) {
            return rack;
        }
        throw new Refused("no Machine Rack here");
    }

    // ---- helpers -----------------------------------------------------------------------------------

    /** Item by id ("minecraft:cobblestone"), if there is one. */
    public static Optional<Item> item(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? Optional.empty() : BuiltInRegistries.ITEM.getOptional(rl);
    }

    private static NetworkManager check(ServerLevel level, BlockPos pos, Permission permission) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("ComputerAccess may only be used on the server thread");
        }
        NetworkManager manager = NetworkManager.get(level);
        if (!allowed(level.getServer(), manager.policyAt(pos), Placers.get(level).placer(pos), permission)) {
            throw new Refused("permission denied: " + permission.name().toLowerCase(Locale.ROOT));
        }
        return manager;
    }

    static boolean allowed(net.minecraft.server.MinecraftServer server, SecurityPolicy policy, Optional<UUID> placer,
            Permission permission) {
        return !policy.secured() || placer.filter(p -> policy.allows(p, dev.rackmount.security.Teams.keysOf(server, p),
                permission)).isPresent();
    }

    private static NetworkManager.Running running(ServerLevel level, BlockPos pos, Permission permission) {
        NetworkManager.Running r = check(level, pos, permission).runningAt(pos, false);
        if (r == null) {
            throw new Refused("network is not running");
        }
        return r;
    }
}
