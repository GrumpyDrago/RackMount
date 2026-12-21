package dev.rackmount.content;

import dev.rackmount.Rackmount;
import dev.rackmount.content.blockentity.LoadBankRackBlockEntity;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.blockentity.TerminalBlockEntity;
import dev.rackmount.content.blockentity.UpsRackBlockEntity;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Block entity types. Rack block entities hold settings only and never tick (CLAUDE.md rule 4). */
public final class RackmountBlockEntities {

    public static final DeferredRegister<BlockEntityType<?>> TYPES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, Rackmount.MOD_ID);

    public static final Supplier<BlockEntityType<LoadBankRackBlockEntity>> LOAD_BANK_RACK = TYPES.register("load_bank_rack",
            () -> BlockEntityType.Builder.of(LoadBankRackBlockEntity::new, RackmountBlocks.LOAD_BANK_RACK.get()).build(null));

    public static final Supplier<BlockEntityType<UpsRackBlockEntity>> UPS_RACK = TYPES.register("ups_rack",
            () -> BlockEntityType.Builder.of(UpsRackBlockEntity::new, RackmountBlocks.UPS_RACK.get()).build(null));

    public static final Supplier<BlockEntityType<StorageRackBlockEntity>> STORAGE_RACK = TYPES.register("storage_rack",
            () -> BlockEntityType.Builder.of(StorageRackBlockEntity::new, RackmountBlocks.STORAGE_RACK.get()).build(null));

    public static final Supplier<BlockEntityType<TerminalBlockEntity>> TERMINAL = TYPES.register("terminal",
            () -> BlockEntityType.Builder.of(TerminalBlockEntity::new, RackmountBlocks.TERMINAL.get(),
                    RackmountBlocks.PATTERN_TERMINAL.get()).build(null));

    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.MachineRackBlockEntity>> MACHINE_RACK =
            TYPES.register("machine_rack", () -> BlockEntityType.Builder.of(
                    dev.rackmount.content.blockentity.MachineRackBlockEntity::new, RackmountBlocks.MACHINE_RACK.get()).build(null));

    /** Cables carrying Interface Adapters (plain cables have no block entity). */
    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.CableBlockEntity>> CABLE =
            TYPES.register("cable", () -> BlockEntityType.Builder.of(dev.rackmount.content.blockentity.CableBlockEntity::new,
                    RackmountBlocks.cables().stream().map(d -> (net.minecraft.world.level.block.Block) d.get())
                            .toArray(net.minecraft.world.level.block.Block[]::new)).build(null));

    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.SecurityRackBlockEntity>> SECURITY_RACK =
            TYPES.register("security_rack", () -> BlockEntityType.Builder.of(
                    dev.rackmount.content.blockentity.SecurityRackBlockEntity::new, RackmountBlocks.SECURITY_RACK.get()).build(null));

    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.EnergyInputAdapterBlockEntity>> ENERGY_INPUT_ADAPTER =
            TYPES.register("energy_input_adapter", () -> BlockEntityType.Builder.of(
                    dev.rackmount.content.blockentity.EnergyInputAdapterBlockEntity::new, RackmountBlocks.ENERGY_INPUT_ADAPTER.get()).build(null));

    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.AccessPointRackBlockEntity>> ACCESS_POINT_RACK =
            TYPES.register("access_point_rack", () -> BlockEntityType.Builder.of(
                    dev.rackmount.content.blockentity.AccessPointRackBlockEntity::new, RackmountBlocks.ACCESS_POINT_RACK.get()).build(null));

    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.PatternRackBlockEntity>> PATTERN_RACK =
            TYPES.register("pattern_rack", () -> BlockEntityType.Builder.of(
                    dev.rackmount.content.blockentity.PatternRackBlockEntity::new, RackmountBlocks.PATTERN_RACK.get()).build(null));

    public static final Supplier<BlockEntityType<dev.rackmount.content.blockentity.ComputeRackBlockEntity>> COMPUTE_RACK =
            TYPES.register("compute_rack", () -> BlockEntityType.Builder.of(
                    dev.rackmount.content.blockentity.ComputeRackBlockEntity::new, RackmountBlocks.COMPUTE_RACK.get()).build(null));

    private RackmountBlockEntities() {
    }
}