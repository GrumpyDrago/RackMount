package dev.rackmount.world;

import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * What a block-tooltip mod (Jade) shows for a Rackmount block (DESIGN.md §12): written on the
 * main thread from what the server knows, turned into lines on the client. No Jade class here,
 * so it is tested without Jade.
 */
public final class BlockInfo {

    private BlockInfo() {
    }

    /** Server side (main thread): the facts about the block at {@code pos}. */
    public static void write(ServerLevel level, BlockPos pos, BlockEntity be, CompoundTag tag) {
        NetworkAdmin.at(level, pos).ifPresent(s -> {
            tag.putLong("net_id", s.id());
            tag.putString("net_status", s.running() ? (s.online() ? "online" : "no_power")
                    : s.status().name().toLowerCase(Locale.ROOT));
            if (level.getBlockState(pos).getBlock() instanceof ControllerBlock) {
                tag.putInt("net_size", s.size());
                tag.putLong("ports_used", s.portsUsed());
                tag.putLong("ports_cap", s.portsCapacity());
                tag.putLong("cost", s.cost());
                tag.putLong("stored", s.stored());
                tag.putLong("capacity", s.capacity());
            }
        });
        if (level.getBlockState(pos).getBlock() instanceof ControllerBlock
                || be instanceof dev.rackmount.content.blockentity.EnergyInputAdapterBlockEntity) {
            NetworkManager.get(level).powerAt(pos).ifPresent(p -> {
                if (be instanceof dev.rackmount.content.blockentity.EnergyInputAdapterBlockEntity) {
                    tag.putLong("stored", p.stored());
                    tag.putLong("capacity", p.capacity());
                }
                tag.putLong("input_rate", p.inputRate());
                tag.putLong("demand_rate", p.demandRate());
                dev.rackmount.core.power.PowerWarning w = dev.rackmount.core.power.PowerWarning.of(p);
                if (w.kind() != dev.rackmount.core.power.PowerWarning.Kind.NONE) {
                    tag.putString("warn", w.kind().name());
                    tag.putLong("warn_input", w.input());
                    tag.putLong("warn_demand", w.demand());
                    tag.putLong("warn_left", w.ticksLeft());
                }
            });
        }
        if (be instanceof RackBlockEntity rack) {
            tag.putLong("draw", rack.draw());
            tag.putInt("ports", rack.ports());
        }
        if (be instanceof MachineRackBlockEntity machine) {
            tag.putString("machine", machine.status().key());
            tag.putInt("progress", machine.progress());
            machine.type().ifPresent(t -> tag.putString("machine_item", t.machineItem().toString()));
            machine.tankKey().ifPresent(k -> {
                tag.putString("tank", k.id().toString());
                tag.putLong("tank_amount", machine.tankAmount());
            });
            machine.fluidKey().ifPresent(k -> {
                tag.putString("fluid", net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(k.fluid()).toString());
                tag.putLong("fluid_amount", machine.fluidAmount());
            });
            machine.fluidOutKey().ifPresent(k -> {
                tag.putString("fluid_out", net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(k.fluid()).toString());
                tag.putLong("fluid_out_amount", machine.fluidOutAmount());
            });
        }
        if (be instanceof StorageRackBlockEntity storage) {
            int mounted = 0;
            int servers = 0;
            for (int i = 0; i < storage.slots().getContainerSize(); i++) {
                ServerSlotState state = storage.slotState(i);
                if (state != ServerSlotState.EMPTY) {
                    servers++;
                }
                if (state == ServerSlotState.MOUNTED) {
                    mounted++;
                }
            }
            tag.putInt("servers", servers);
            tag.putInt("mounted", mounted);
        }
    }

    /** Client side: the tooltip lines for what {@link #write} wrote. */
    public static List<Component> lines(CompoundTag tag) {
        List<Component> out = new ArrayList<>();
        if (tag.contains("net_status")) {
            long id = tag.getLong("net_id");
            Component state = Component.translatable("commands.rackmount.state." + tag.getString("net_status"));
            out.add(id > 0 ? Component.translatable("jade.rackmount.network", id, state)
                    : Component.translatable("jade.rackmount.network.inert", state).withStyle(ChatFormatting.GRAY));
        }
        if (tag.contains("net_size")) {
            out.add(Component.translatable("jade.rackmount.controller", tag.getInt("net_size"), tag.getLong("ports_used"),
                    tag.getLong("ports_cap"), tag.getLong("cost")));
        }
        if (tag.contains("stored")) {
            out.add(Component.translatable("jade.rackmount.energy", tag.getLong("stored"), tag.getLong("capacity")));
        }
        if (tag.contains("input_rate")) {
            out.add(Component.translatable("jade.rackmount.power_rates", tag.getLong("input_rate"), tag.getLong("demand_rate")));
        }
        if (tag.contains("warn")) {
            for (dev.rackmount.core.power.PowerWarning.Kind k : dev.rackmount.core.power.PowerWarning.Kind.values()) {
                if (k.name().equals(tag.getString("warn"))) {
                    Component line = dev.rackmount.content.PowerMessages.warning(new dev.rackmount.core.power.PowerWarning(k,
                            tag.getLong("warn_input"), tag.getLong("warn_demand"), tag.getLong("warn_left")));
                    if (line != null) {
                        out.add(line);
                    }
                }
            }
        }
        if (tag.contains("draw")) {
            out.add(Component.translatable("jade.rackmount.rack", tag.getLong("draw"), tag.getInt("ports")));
        }
        if (tag.contains("machine")) {
            Component status = Component.translatable("gui.rackmount.machine.status." + tag.getString("machine"));
            out.add(Component.translatable("jade.rackmount.machine", status, tag.getInt("progress") / 10));
            if (tag.contains("machine_item")) {
                out.add(Component.translatable("jade.rackmount.machine_type", net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .get(ResourceLocation.parse(tag.getString("machine_item"))).getDescription()));
            }
            if (tag.contains("tank")) {
                ChemicalKey key = new ChemicalKey(ResourceLocation.parse(tag.getString("tank")));
                out.add(Component.translatable("gui.rackmount.machine.tank", ChemicalBridge.get().name(key),
                        tag.getLong("tank_amount")));
            }
            for (String name : new String[] {"fluid", "fluid_out"}) {
                if (tag.contains(name)) {
                    var fluid = net.minecraft.core.registries.BuiltInRegistries.FLUID.get(ResourceLocation.parse(tag.getString(name)));
                    out.add(Component.translatable("gui.rackmount.machine." + name,
                            new net.neoforged.neoforge.fluids.FluidStack(fluid, 1).getHoverName(), tag.getLong(name + "_amount")));
                }
            }
        }
        if (tag.contains("servers")) {
            out.add(Component.translatable("jade.rackmount.storage", tag.getInt("mounted"), tag.getInt("servers")));
        }
        return out;
    }
}
