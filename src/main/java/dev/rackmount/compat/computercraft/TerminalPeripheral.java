package dev.rackmount.compat.computercraft;

import dan200.computercraft.api.lua.ILuaContext;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.rackmount.core.storage.StorageUnit;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.ComputerAccess;
import dev.rackmount.world.NetworkAdmin;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;

/**
 * A Terminal as a peripheral ({@code rackmount_terminal}, DESIGN.md §12): reads its network's
 * storage and status and runs autocrafting, with the permissions of the Terminal's placer. Calls
 * that read storage wait for the network's thread (see {@link Replies}); the rest run on the main
 * thread. Nothing here touches the world off the main thread (CLAUDE.md rule 1).
 */
public class TerminalPeripheral implements IPeripheral {

    static final String TYPE = "rackmount_terminal";

    private final ServerLevel level;
    private final BlockPos pos;

    TerminalPeripheral(ServerLevel level, BlockPos pos) {
        this.level = level;
        this.pos = pos.immutable();
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public boolean equals(IPeripheral other) {
        return other instanceof TerminalPeripheral t && t.level == level && t.pos.equals(pos);
    }

    // ---- storage and status ------------------------------------------------------------------------

    /** {online, energy, energyCapacity, draw, portsUsed, portsCapacity}. */
    @LuaFunction(mainThread = true)
    public final Map<String, Object> getStatus() throws LuaException {
        ComputerAccess.Status s = call(() -> ComputerAccess.status(level, pos));
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("online", s.online());
        t.put("energy", s.energy());
        t.put("energyCapacity", s.energyCapacity());
        t.put("draw", s.draw());
        t.put("portsUsed", s.portsUsed());
        t.put("portsCapacity", s.portsCapacity());
        return t;
    }

    @LuaFunction(mainThread = true)
    public final boolean isOnline() throws LuaException {
        return call(() -> ComputerAccess.status(level, pos)).online();
    }

    /** Every item in storage, most first: {name, count, displayName, components[, infinite]}. */
    @LuaFunction
    public final MethodResult listItems(IComputerAccess computer, ILuaContext context) throws LuaException {
        return Replies.await(computer, context, answer -> ComputerAccess.items(level, pos, items -> {
            List<Map<String, Object>> out = new ArrayList<>();
            items.forEach(e -> out.add(item(e.getKey(), e.getValue())));
            answer.accept(new Object[] {out});
        }, error -> answer.accept(new Object[] {null, error})));
    }

    /** Every fluid in storage (mB), most first: {name, amount, displayName[, infinite]}. */
    @LuaFunction
    public final MethodResult listFluids(IComputerAccess computer, ILuaContext context) throws LuaException {
        return Replies.await(computer, context, answer -> ComputerAccess.fluids(level, pos, fluids -> {
            List<Map<String, Object>> out = new ArrayList<>();
            fluids.forEach(e -> out.add(fluid(e.getKey(), e.getValue())));
            answer.accept(new Object[] {out});
        }, error -> answer.accept(new Object[] {null, error})));
    }

    /** How many of an item storage holds, all variants together. */
    @LuaFunction
    public final MethodResult getItemCount(IComputerAccess computer, ILuaContext context, String name) throws LuaException {
        Item item = item(name);
        return Replies.await(computer, context, answer -> ComputerAccess.items(level, pos, items -> {
            long n = 0;
            for (Map.Entry<ItemKey, Long> e : items) {
                if (e.getKey().item() == item) {
                    n = Math.min(Long.MAX_VALUE / 2, n + e.getValue());
                }
            }
            answer.accept(new Object[] {n});
        }, error -> answer.accept(new Object[] {null, error})));
    }

    // ---- autocrafting ----------------------------------------------------------------------------

    /** What the network's patterns make: {name, displayName, components}. */
    @LuaFunction(mainThread = true)
    public final List<Map<String, Object>> listCraftables() throws LuaException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ItemKey k : call(() -> ComputerAccess.craftables(level, pos))) {
            Map<String, Object> t = item(k, 0);
            t.remove("count");
            out.add(t);
        }
        return out;
    }

    /**
     * Crafts {@code amount} (default 1) of an item, starting the job at once if everything is
     * there. Returns true and the job id, or false, why not and (if items are missing) a table of
     * missing item names to counts.
     */
    @LuaFunction
    public final MethodResult craft(IComputerAccess computer, ILuaContext context, String name, Optional<Long> amount)
            throws LuaException {
        Item item = item(name);
        long n = amount.orElse(1L);
        String requester = "Computer #" + computer.getID();
        return Replies.await(computer, context, answer -> ComputerAccess.craft(level, pos, item, n, requester,
                result -> answer.accept(craftResult(result))));
    }

    private static Object[] craftResult(ComputerAccess.CraftResult r) {
        if (r.jobId() > 0) {
            return new Object[] {true, r.jobId()};
        }
        if (r.missing().isEmpty()) {
            return new Object[] {false, r.error()};
        }
        Map<String, Long> missing = new LinkedHashMap<>();
        r.missing().forEach((k, v) -> missing.merge(BuiltInRegistries.ITEM.getKey(k.item()).toString(), v, Long::sum));
        return new Object[] {false, r.error(), missing};
    }

    /** The network's jobs: {id, name, amount, done, total, status, requester}. */
    @LuaFunction(mainThread = true)
    public final List<Map<String, Object>> getJobs() throws LuaException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (NetworkAdmin.Job j : call(() -> ComputerAccess.jobs(level, pos))) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("id", j.id());
            t.put("name", BuiltInRegistries.ITEM.getKey(j.target().item()).toString());
            t.put("amount", j.amount());
            t.put("done", j.done());
            t.put("total", j.total());
            t.put("status", j.status());
            t.put("requester", j.requester());
            out.add(t);
        }
        return out;
    }

    /** Cancels a job; its items go back to storage. False if there is no such job. */
    @LuaFunction(mainThread = true)
    public final boolean cancelJob(long id) throws LuaException {
        return call(() -> ComputerAccess.cancel(level, pos, id));
    }

    // ---- values ------------------------------------------------------------------------------------

    static Map<String, Object> item(ItemKey key, long count) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", BuiltInRegistries.ITEM.getKey(key.item()).toString());
        t.put("count", count);
        t.put("displayName", key.toStack(1).getHoverName().getString());
        t.put("components", !key.components().isEmpty());
        if (count >= StorageUnit.INFINITE) {
            t.put("infinite", true);
        }
        return t;
    }

    static Map<String, Object> fluid(FluidKey key, long amount) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", BuiltInRegistries.FLUID.getKey(key.fluid()).toString());
        t.put("amount", amount);
        t.put("displayName", key.name().getString());
        if (amount >= StorageUnit.INFINITE) {
            t.put("infinite", true);
        }
        return t;
    }

    static Item item(String name) throws LuaException {
        return ComputerAccess.item(name).orElseThrow(() -> new LuaException("no such item: " + name));
    }

    @FunctionalInterface
    interface Call<T> {
        T get();
    }

    /** Runs a {@link ComputerAccess} call, turning a refusal into a Lua error. */
    static <T> T call(Call<T> call) throws LuaException {
        try {
            return call.get();
        } catch (ComputerAccess.Refused e) {
            throw new LuaException(e.getMessage());
        }
    }
}
