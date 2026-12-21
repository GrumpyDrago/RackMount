package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.CableBlockEntity;
import dev.rackmount.content.blockentity.InterfaceAdapter;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import org.slf4j.Logger;

/**
 * The main-thread half of a network's Interface Adapters (DESIGN.md §14.3). Main thread only
 * (CLAUDE.md rule 1); the adapters and their cables never tick (rule 4). Each adapter is known by its
 * cable's position and its side ({@link Side}).
 *
 * <ul>
 * <li><b>Import:</b> a rack's buffer is taken out whole and sent to the network, which stores what
 * fits; the rest comes back to the buffer. At most one import per rack is in transit.</li>
 * <li><b>Export:</b> every {@code exportTicks} (doubling up to {@code idleBackoffTicks} while nothing
 * moves) the rack works out per stock slot how much the faced inventory should get and can take
 * (simulated), the network takes that out of storage, and the main thread puts it in. What the
 * target refuses by then goes back to storage; what storage cannot take back goes into the rack's
 * buffer, so nothing is lost or doubled (CLAUDE.md rule 5).</li>
 * </ul>
 *
 * <p>Chemicals (Mekanism, DESIGN.md §12) take the same paths as fluids, through {@link ChemicalBridge}.
 * <ul>
 * </ul>
 *
 * <p>Everything in transit is in exactly one place: removed from the buffer (or storage) before it
 * is sent, and put somewhere by whichever transfer callback runs ({@link RuntimeService#transfer}).
 */
public final class InterfaceWork {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** One adapter: the cable it sits on and its side. */
    record Side(BlockPos pos, Direction face) {
    }

    /** Test hook: runs on the main thread just before exported things go into the target. */
    public static volatile Consumer<BlockPos> beforeDeliver;

    private static final class State {
        boolean importing;
        boolean exporting;
        long nextExport;
        int interval = -1;
        /** Imports that store nothing (no or full storage) back off like idle exports. */
        long nextImport;
        int importInterval = -1;
    }

    /** One export slot's share of an export: an item, a fluid or a chemical, and how much. */
    private record Plan(ItemKey item, FluidKey fluid, ChemicalKey chemical, long amount) {
    }

    private final NetworkManager.Running running;
    private final Map<Side, State> racks = new LinkedHashMap<>();
    boolean topologyChanged = true;

    InterfaceWork(NetworkManager.Running running) {
        this.running = running;
    }

    /** Settings of an adapter on the cable at {@code pos} changed: export again on the next tick. */
    void changed(BlockPos pos) {
        racks.forEach((side, st) -> {
            if (side.pos().equals(pos)) {
                st.interval = -1;
                st.nextExport = 0;
                st.importInterval = -1;
                st.nextImport = 0;
            }
        });
    }

    /** Imports and exports in transit (tests, diagnostics). */
    int busy() {
        int n = 0;
        for (State st : racks.values()) {
            n += (st.importing ? 1 : 0) + (st.exporting ? 1 : 0);
        }
        return n;
    }

    // ---- per tick ------------------------------------------------------------------------------------

    void tick(ServerLevel level, RuntimeService service, long now) {
        if (topologyChanged) {
            topologyChanged = false;
            Set<Side> present = new HashSet<>();
            for (BlockPos pos : running.topology.positions(NodeKind.RACK)) {
                if (LoadedBlocks.blockEntity(level, pos) instanceof CableBlockEntity cable) {
                    for (InterfaceAdapter a : cable.adapters()) {
                        Side side = new Side(pos, a.facing());
                        present.add(side);
                        racks.computeIfAbsent(side, p -> new State());
                    }
                }
            }
            racks.keySet().retainAll(present);
        }
        racks.forEach((side, st) -> {
            BlockPos pos = side.pos();
            InterfaceAdapter rack = adapter(level, side);
            if (rack == null || rack.host().status() != RackStatus.ONLINE) {
                return;
            }
            if (!st.importing && now >= st.nextImport && rack.hasImports()) {
                importFrom(level, service, pos, rack, st);
            }
            if (!st.exporting && now >= st.nextExport) {
                export(level, service, pos, rack, st, now);
            }
        });
    }

    /** The adapter, if its cable is loaded and still carries it (never loads a chunk, §4). */
    static InterfaceAdapter adapter(ServerLevel level, Side side) {
        return LoadedBlocks.blockEntity(level, side.pos()) instanceof CableBlockEntity cable ? cable.adapter(side.face()) : null;
    }

    // ---- import --------------------------------------------------------------------------------------

    private void importFrom(ServerLevel level, RuntimeService service, BlockPos pos, InterfaceAdapter rack, State st) {
        Side side = new Side(pos, rack.facing());
        Map<ItemKey, Long> items = new LinkedHashMap<>();
        for (ItemStack s : rack.takeItems()) {
            items.merge(ItemKey.of(s), (long) s.getCount(), Long::sum);
        }
        Transit in = new Transit(items, rack.takeFluids(), rack.takeChemicals());
        st.importing = true;
        service.transfer(running.host, in::storeInto, left -> {
            st.importing = false;
            backOffImport(st, level.getGameTime(), left.total() < in.total());
            toBuffer(level, side, left);
        }, () -> {
            st.importing = false;
            backOffImport(st, level.getGameTime(), false);
            toBuffer(level, side, in);
        });
    }

    private static void backOffImport(State st, long now, boolean stored) {
        int base = RackmountConfig.INTERFACE_EXPORT_TICKS.get();
        int max = Math.max(base, RackmountConfig.INTERFACE_IDLE_BACKOFF_TICKS.get());
        if (stored) {
            st.importInterval = -1;
            st.nextImport = 0; // keep going while it works
        } else {
            st.importInterval = st.importInterval < 0 ? base : Math.min(max, st.importInterval * 2);
            st.nextImport = now + st.importInterval;
        }
    }

    // ---- export --------------------------------------------------------------------------------------

    private void export(ServerLevel level, RuntimeService service, BlockPos pos, InterfaceAdapter rack,
                        State st, long now) {
        Direction face = rack.facing();
        BlockPos target = pos.relative(face);
        if (!level.isLoaded(target)) {
            schedule(st, now, false);
            return;
        }
        IItemHandler items = level.getCapability(Capabilities.ItemHandler.BLOCK, target, face.getOpposite());
        IFluidHandler fluids = level.getCapability(Capabilities.FluidHandler.BLOCK, target, face.getOpposite());
        ChemicalBridge.Handler chemicals = null;
        List<Plan> plans = new ArrayList<>();
        for (int i = 0; i < InterfaceAdapter.STOCK_SLOTS; i++) {
            InterfaceAdapter.Stock s = rack.stock(i);
            s.itemKey().ifPresent(key -> {
                if (items == null) {
                    return;
                }
                int max = Math.min(RackmountConfig.INTERFACE_EXPORT_ITEMS.get(), key.toStack(1).getMaxStackSize());
                long want = s.pushAll() ? max : Math.min(max, s.amount() - count(items, key));
                if (want > 0) {
                    ItemStack left = ItemHandlerHelper.insertItemStacked(items, key.toStack((int) want), true);
                    want -= left.getCount();
                }
                if (want > 0) {
                    plans.add(new Plan(key, null, null, want));
                }
            });
            s.fluidKey().ifPresent(key -> {
                if (fluids == null) {
                    return;
                }
                long max = RackmountConfig.INTERFACE_EXPORT_MB.get();
                long want = s.pushAll() ? max : Math.min(max, s.amount() - amount(fluids, key));
                if (want > 0) {
                    want = fluids.fill(key.toStack((int) want), IFluidHandler.FluidAction.SIMULATE);
                }
                if (want > 0) {
                    plans.add(new Plan(null, key, null, want));
                }
            });
            if (s.chemicalKey().isPresent()) {
                if (chemicals == null) {
                    chemicals = ChemicalBridge.get().block(level, target, face.getOpposite()).orElse(null);
                    if (chemicals == null) {
                        continue;
                    }
                }
                ChemicalKey key = s.chemicalKey().get();
                long max = RackmountConfig.INTERFACE_EXPORT_MB.get();
                long want = s.pushAll() ? max : Math.min(max, s.amount() - chemicals.amount(key));
                if (want > 0) {
                    want = chemicals.insert(key, want, true);
                }
                if (want > 0) {
                    plans.add(new Plan(null, null, key, want));
                }
            }
        }
        if (plans.isEmpty()) {
            schedule(st, now, false);
            return;
        }
        st.exporting = true;
        service.transfer(running.host, n -> {
            long[] got = new long[plans.size()];
            for (int i = 0; i < plans.size(); i++) {
                Plan p = plans.get(i);
                if (p.item() != null) {
                    got[i] = n.accessibleItems().map(s -> StorageOps.extractUpTo(s, p.item(), p.amount())).orElse(0L);
                } else if (p.fluid() != null) {
                    got[i] = n.accessibleFluids().map(s -> StorageOps.extractUpTo(s, p.fluid(), p.amount())).orElse(0L);
                } else {
                    got[i] = n.accessibleChemicals().map(s -> StorageOps.extractUpTo(s, p.chemical(), p.amount())).orElse(0L);
                }
            }
            return got;
        }, got -> {
            st.exporting = false;
            deliver(level, service, pos, face, plans, got, st);
        }, () -> {
            st.exporting = false; // nothing was taken out
            schedule(st, level.getGameTime(), false);
        });
    }

    /** Puts what storage gave into the target; whatever it refuses goes back (rollback). */
    private void deliver(ServerLevel level, RuntimeService service, BlockPos pos, Direction face, List<Plan> plans,
                         long[] got, State st) {
        Consumer<BlockPos> hook = beforeDeliver;
        if (hook != null) {
            hook.accept(pos);
        }
        BlockPos target = pos.relative(face);
        boolean loaded = level.isLoaded(target);
        IItemHandler items = loaded ? level.getCapability(Capabilities.ItemHandler.BLOCK, target, face.getOpposite()) : null;
        IFluidHandler fluids = loaded ? level.getCapability(Capabilities.FluidHandler.BLOCK, target, face.getOpposite()) : null;
        ChemicalBridge.Handler chemicals = !loaded || plans.stream().allMatch(p -> p.chemical() == null) ? null
                : ChemicalBridge.get().block(level, target, face.getOpposite()).orElse(null);
        Map<ItemKey, Long> backItems = new LinkedHashMap<>();
        Map<FluidKey, Long> backFluids = new LinkedHashMap<>();
        Map<ChemicalKey, Long> backChemicals = new LinkedHashMap<>();
        long moved = 0;
        for (int i = 0; i < plans.size(); i++) {
            Plan p = plans.get(i);
            long n = got[i];
            if (n <= 0) {
                continue;
            }
            if (p.item() != null) {
                ItemStack left = items == null ? p.item().toStack((int) n)
                        : ItemHandlerHelper.insertItemStacked(items, p.item().toStack((int) n), false);
                moved += n - left.getCount();
                if (!left.isEmpty()) {
                    backItems.merge(p.item(), (long) left.getCount(), Long::sum);
                }
            } else if (p.fluid() != null) {
                int filled = fluids == null ? 0 : fluids.fill(p.fluid().toStack((int) n), IFluidHandler.FluidAction.EXECUTE);
                moved += filled;
                if (filled < n) {
                    backFluids.merge(p.fluid(), n - filled, Long::sum);
                }
            } else {
                long put = chemicals == null ? 0 : Math.max(0, Math.min(n, chemicals.insert(p.chemical(), n, false)));
                moved += put;
                if (put < n) {
                    backChemicals.merge(p.chemical(), n - put, Long::sum);
                }
            }
        }
        Transit back = new Transit(backItems, backFluids, backChemicals);
        if (!back.isEmpty()) {
            toStorage(level, service, new Side(pos, face), back);
        }
        schedule(st, level.getGameTime(), moved > 0);
    }

    private static void schedule(State st, long now, boolean moved) {
        int base = RackmountConfig.INTERFACE_EXPORT_TICKS.get();
        int max = Math.max(base, RackmountConfig.INTERFACE_IDLE_BACKOFF_TICKS.get());
        st.interval = moved || st.interval < 0 ? base : Math.min(max, st.interval * 2);
        st.nextExport = now + st.interval;
    }

    private static long count(IItemHandler handler, ItemKey key) {
        long n = 0;
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (!s.isEmpty() && s.is(key.item()) && key.equals(ItemKey.of(s))) {
                n += s.getCount();
            }
        }
        return n;
    }

    private static long amount(IFluidHandler handler, FluidKey key) {
        long n = 0;
        for (int i = 0; i < handler.getTanks(); i++) {
            FluidStack f = handler.getFluidInTank(i);
            if (!f.isEmpty() && key.equals(FluidKey.of(f))) {
                n += f.getAmount();
            }
        }
        return n;
    }

    // ---- returns -------------------------------------------------------------------------------------

    /** Exported things the target refused: back into storage, else into the adapter's buffer. */
    private void toStorage(ServerLevel level, RuntimeService service, Side side, Transit back) {
        service.transfer(running.host, back::storeInto, left -> toBuffer(level, side, left), () -> toBuffer(level, side, back));
    }

    /**
     * Into the adapter's buffer (past its size if need be), or dropped where it stood if the adapter
     * is gone. Fluids and chemicals without an adapter cannot be dropped: they are logged as lost.
     */
    static void toBuffer(ServerLevel level, Side side, Transit t) {
        BlockPos pos = side.pos();
        InterfaceAdapter rack = adapter(level, side);
        t.items().forEach((key, count) -> {
            long left = count;
            int max = key.toStack(1).getMaxStackSize();
            while (left > 0) {
                int n = (int) Math.min(left, max);
                ItemStack stack = key.toStack(n);
                if (rack != null) {
                    rack.giveBack(stack);
                } else {
                    Block.popResource(level, pos, stack);
                }
                left -= n;
            }
        });
        t.fluids().forEach((key, amount) -> {
            if (rack != null) {
                rack.giveBackFluid(key, amount);
            } else {
                LOGGER.warn("Interface Adapter at {} {} is gone: {} mB of {} could not be put anywhere", pos, side.face(), amount, key);
            }
        });
        t.chemicals().forEach((key, amount) -> {
            if (rack != null) {
                rack.giveBackChemical(key, amount);
            } else {
                LOGGER.warn("Interface Adapter at {} {} is gone: {} mB of chemical {} could not be put anywhere", pos, side.face(), amount, key);
            }
        });
    }
}
