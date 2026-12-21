package dev.rackmount.compat.computercraft;

import dan200.computercraft.api.filesystem.Mount;
import dan200.computercraft.api.filesystem.WritableMount;
import dan200.computercraft.api.lua.ILuaContext;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaTask;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.api.peripheral.PeripheralCapability;
import dan200.computercraft.api.peripheral.WorkMonitor;
import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.gametest.CraftingGameTestAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * CC: Tweaked peripherals (DESIGN.md §12), driven as a computer would: through the capability, with
 * a stand-in computer that records the events it is sent and a Lua context that runs main-thread
 * tasks at once (the tests are on the main thread).
 *
 * <p>Registered through {@code RegisterGameTestsEvent} only when CC: Tweaked is loaded: this class
 * names CC classes, so it carries no {@code @GameTestHolder} (NeoForge loads every class with that
 * annotation; CLAUDE.md rule 7). Each test names the {@code rackmount} template namespace itself.
 */
@PrefixGameTestTemplate(false)
public final class ComputerCraftGameTests {

    private static final String NS = Rackmount.MOD_ID;

    private ComputerCraftGameTests() {
    }

    /** A computer that keeps the events queued to it. */
    static final class FakeComputer implements IComputerAccess {
        final List<Object[]> events = new ArrayList<>();
        boolean detached;

        @Override
        public String mount(String desiredLocation, Mount mount, String driveName) {
            return null;
        }

        @Override
        public String mountWritable(String desiredLocation, WritableMount mount, String driveName) {
            return null;
        }

        @Override
        public void unmount(String location) {
        }

        @Override
        public int getID() {
            return 42;
        }

        @Override
        public void queueEvent(String event, Object... arguments) {
            if (detached) {
                throw new dan200.computercraft.api.peripheral.NotAttachedException();
            }
            Object[] e = new Object[arguments.length + 1];
            e[0] = event;
            System.arraycopy(arguments, 0, e, 1, arguments.length);
            events.add(e);
        }

        @Override
        public String getAttachmentName() {
            return "top";
        }

        @Override
        public Map<String, IPeripheral> getAvailablePeripherals() {
            return Map.of();
        }

        @Override
        public IPeripheral getAvailablePeripheral(String name) {
            return null;
        }

        @Override
        public WorkMonitor getMainThreadMonitor() {
            return null;
        }
    }

    /** Runs main-thread tasks straight away. */
    static final ILuaContext CONTEXT = new ILuaContext() {
        @Override
        public long issueMainThreadTask(LuaTask task) throws LuaException {
            task.execute();
            return 1;
        }
    };

    private static IPeripheral peripheral(GameTestHelper h, BlockPos pos) {
        return h.getLevel().getCapability(PeripheralCapability.get(), h.absolutePos(pos), Direction.UP);
    }

    /** Resumes a waiting call with the events the computer got, until it answers. */
    private static Object[] answer(GameTestHelper h, FakeComputer computer, MethodResult[] waiting) throws LuaException {
        h.assertTrue(waiting[0].getCallback() != null, "the call did not wait");
        if (computer.events.isEmpty()) {
            throw new GameTestAssertException("no answer yet");
        }
        while (!computer.events.isEmpty()) {
            Object[] event = computer.events.remove(0);
            h.assertTrue(Replies.EVENT.equals(event[0]), "unexpected event " + event[0]);
            // Lua numbers come back as doubles.
            Object[] lua = {event[0], ((Number) event[1]).doubleValue()};
            waiting[0] = waiting[0].getCallback().resume(lua);
            if (waiting[0].getCallback() == null) {
                return waiting[0].getResult();
            }
        }
        throw new GameTestAssertException("answer was for another call");
    }

    private static void expectLuaError(GameTestHelper h, LuaCall call, String expected) {
        try {
            call.run();
        } catch (LuaException e) {
            h.assertTrue(e.getMessage().equals(expected), "Lua error \"" + e.getMessage() + "\", expected \"" + expected + "\"");
            return;
        }
        throw new GameTestAssertException("no Lua error, expected \"" + expected + "\"");
    }

    @FunctionalInterface
    private interface LuaCall {
        void run() throws LuaException;
    }

    private static void unchecked(LuaCall call) {
        try {
            call.run();
        } catch (LuaException e) {
            throw new GameTestAssertException("Lua error: " + e.getMessage());
        }
    }

    // ---- tests -------------------------------------------------------------------------------------

    @GameTest(template = "empty", templateNamespace = NS, batch = "computercraft15", timeoutTicks = 1200)
    public static void terminalPeripheralReadsAndCrafts(GameTestHelper h) {
        CraftingGameTestAccess.build(h);
        BlockPos terminal = CraftingGameTestAccess.TERMINAL;
        FakeComputer computer = new FakeComputer();
        MethodResult[] waiting = new MethodResult[1];
        Object[][] got = new Object[1][];
        CraftingGameTestAccess.Stored stored = new CraftingGameTestAccess.Stored();
        h.startSequence()
                .thenWaitUntil(() -> CraftingGameTestAccess.ready(h))
                .thenExecute(() -> CraftingGameTestAccess.store(h, Map.of(Items.OAK_LOG, 2L, Items.COBBLESTONE, 30L)))
                .thenWaitUntil(() -> stored.expect(h, Map.of(Items.OAK_LOG, 2L, Items.COBBLESTONE, 30L)))
                .thenExecute(() -> unchecked(() -> {
                    IPeripheral p = peripheral(h, terminal);
                    h.assertTrue(p instanceof TerminalPeripheral && p.getType().equals("rackmount_terminal"), "terminal peripheral " + p);
                    IPeripheral m = peripheral(h, CraftingGameTestAccess.FURNACE);
                    h.assertTrue(m instanceof MachineRackPeripheral && m.getType().equals("rackmount_machine_rack"), "machine peripheral " + m);
                    h.assertTrue(peripheral(h, CraftingGameTestAccess.STORAGE) == null, "a Storage Rack is a peripheral");
                    TerminalPeripheral t = (TerminalPeripheral) p;
                    h.assertTrue(t.isOnline() && Boolean.TRUE.equals(t.getStatus().get("online")), "status " + t.getStatus());
                    h.assertTrue(t.listCraftables().stream().anyMatch(c -> "minecraft:oak_planks".equals(c.get("name"))),
                            "craftables " + t.listCraftables());
                    waiting[0] = t.listItems(computer, CONTEXT);
                }))
                .thenWaitUntil(() -> unchecked(() -> got[0] = answer(h, computer, waiting)))
                .thenExecute(() -> unchecked(() -> {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> items = (List<Map<String, Object>>) got[0][0];
                    h.assertTrue(items.size() == 2 && "minecraft:cobblestone".equals(items.get(0).get("name"))
                            && Long.valueOf(30).equals(items.get(0).get("count")), "listItems " + items);
                    waiting[0] = ((TerminalPeripheral) peripheral(h, terminal)).craft(computer, CONTEXT, "minecraft:oak_planks", Optional.of(8L));
                }))
                .thenWaitUntil(() -> unchecked(() -> got[0] = answer(h, computer, waiting)))
                .thenExecute(() -> h.assertTrue(Boolean.TRUE.equals(got[0][0]) && got[0][1] instanceof Long id && id > 0,
                        "craft returned " + java.util.Arrays.toString(got[0])))
                .thenWaitUntil(() -> stored.expect(h, Map.of(Items.OAK_PLANKS, 8L, Items.COBBLESTONE, 30L)))
                .thenExecute(() -> unchecked(() -> {
                    TerminalPeripheral t = (TerminalPeripheral) peripheral(h, terminal);
                    waiting[0] = t.getItemCount(computer, CONTEXT, "minecraft:oak_planks");
                }))
                .thenWaitUntil(() -> unchecked(() -> got[0] = answer(h, computer, waiting)))
                .thenExecute(() -> {
                    h.assertTrue(Long.valueOf(8).equals(got[0][0]), "getItemCount " + java.util.Arrays.toString(got[0]));
                    TerminalPeripheral t = (TerminalPeripheral) peripheral(h, terminal);
                    expectLuaError(h, () -> t.craft(computer, CONTEXT, "nosuchmod:thing", Optional.empty()), "no such item: nosuchmod:thing");
                    h.assertTrue(Replies.pending() == 0, Replies.pending() + " answers never picked up");
                })
                .thenSucceed();
    }

    @GameTest(template = "empty", templateNamespace = NS, batch = "computercraft15", timeoutTicks = 400)
    public static void refusalsAreLuaErrors(GameTestHelper h) {
        // A Terminal on no network: every call is refused, the waiting ones too.
        BlockPos at = new BlockPos(1, 1, 1);
        h.setBlock(at, RackmountBlocks.TERMINAL.get());
        FakeComputer computer = new FakeComputer();
        MethodResult[] waiting = new MethodResult[1];
        h.startSequence()
                .thenExecute(() -> unchecked(() -> {
                    TerminalPeripheral t = (TerminalPeripheral) peripheral(h, at);
                    h.assertFalse(t.isOnline(), "online without a network");
                    expectLuaError(h, t::listCraftables, "network is not running");
                    expectLuaError(h, () -> t.cancelJob(1), "network is not running");
                    waiting[0] = t.listItems(computer, CONTEXT);
                }))
                .thenWaitUntil(() -> h.assertFalse(computer.events.isEmpty(), "no answer"))
                .thenExecute(() -> expectLuaError(h, () -> answer(h, computer, waiting), "network is not running"))
                // A computer that went away while its call ran: the answer is dropped, not kept.
                .thenExecute(() -> unchecked(() -> {
                    computer.detached = true;
                    ((TerminalPeripheral) peripheral(h, at)).listItems(computer, CONTEXT);
                    h.assertTrue(Replies.pending() == 0, Replies.pending() + " answers kept for a detached computer");
                }))
                .thenSucceed();
    }

    @GameTest(template = "empty", templateNamespace = NS, batch = "computercraft15", timeoutTicks = 400)
    public static void machineRackPeripheralChangesSettings(GameTestHelper h) {
        CraftingGameTestAccess.build(h);
        h.startSequence()
                .thenWaitUntil(() -> CraftingGameTestAccess.ready(h))
                .thenExecute(() -> unchecked(() -> {
                    MachineRackPeripheral m = (MachineRackPeripheral) peripheral(h, CraftingGameTestAccess.FURNACE);
                    Map<String, Object> s = m.getStatus();
                    h.assertTrue("rackmount:furnace".equals(s.get("type")), "status " + s);
                    m.setAutoSleep(false);
                    h.assertTrue(Boolean.FALSE.equals(m.getStatus().get("autoSleep")), "auto sleep " + m.getStatus());
                    m.setAutoSleep(true);
                    h.assertTrue(Boolean.TRUE.equals(m.getStatus().get("autoSleep")), "auto sleep " + m.getStatus());
                    expectLuaError(h, () -> m.setSelectedOutput(Optional.of("minecraft:diamond")),
                            "the inputs cannot make minecraft:diamond");
                    m.setSelectedOutput(Optional.empty());
                    h.assertTrue(m.getOutputChoices().isEmpty(), "choices without inputs " + m.getOutputChoices());
                }))
                .thenSucceed();
    }
}
