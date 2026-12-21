package dev.rackmount.compat.computercraft;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.rackmount.world.ComputerAccess;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;

/**
 * A Machine Rack as a peripheral ({@code rackmount_machine_rack}, DESIGN.md §12): its status, and
 * the settings its screen has (auto sleep, chosen output). Reads need VIEW and changes CONFIGURE of
 * the rack's placer. Every call runs on the main thread.
 */
public class MachineRackPeripheral implements IPeripheral {

    static final String TYPE = "rackmount_machine_rack";

    private final ServerLevel level;
    private final BlockPos pos;

    MachineRackPeripheral(ServerLevel level, BlockPos pos) {
        this.level = level;
        this.pos = pos.immutable();
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public boolean equals(IPeripheral other) {
        return other instanceof MachineRackPeripheral m && m.level == level && m.pos.equals(pos);
    }

    /** {status, progress (0..1), type, autoSleep, selectedOutput, group = {id, name, mode}}. */
    @LuaFunction(mainThread = true)
    public final Map<String, Object> getStatus() throws LuaException {
        ComputerAccess.Machine m = TerminalPeripheral.call(() -> ComputerAccess.machine(level, pos));
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("status", m.status());
        t.put("progress", m.progress());
        m.type().ifPresent(type -> t.put("type", type.toString()));
        t.put("autoSleep", m.autoSleep());
        m.selected().ifPresent(item -> t.put("selectedOutput", name(item)));
        m.group().ifPresent(g -> {
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("id", g.id());
            group.put("name", g.name());
            group.put("mode", g.mode().name().toLowerCase(Locale.ROOT));
            group.put("members", g.members().size());
            t.put("group", group);
        });
        return t;
    }

    /** The outputs its inputs can make now, by item id. */
    @LuaFunction(mainThread = true)
    public final List<String> getOutputChoices() throws LuaException {
        return TerminalPeripheral.call(() -> ComputerAccess.machine(level, pos)).choices().stream()
                .map(MachineRackPeripheral::name).toList();
    }

    @LuaFunction(mainThread = true)
    public final void setAutoSleep(boolean autoSleep) throws LuaException {
        TerminalPeripheral.call(() -> {
            ComputerAccess.setAutoSleep(level, pos, autoSleep);
            return null;
        });
    }

    /** Chooses the output to make, by item id; nil goes back to the default. */
    @LuaFunction(mainThread = true)
    public final void setSelectedOutput(Optional<String> name) throws LuaException {
        Item item = name.isPresent() ? TerminalPeripheral.item(name.get()) : null;
        TerminalPeripheral.call(() -> {
            ComputerAccess.setSelected(level, pos, item);
            return null;
        });
    }

    private static String name(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }
}
