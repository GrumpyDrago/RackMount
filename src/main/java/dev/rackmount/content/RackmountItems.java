package dev.rackmount.content;

import dev.rackmount.Rackmount;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.content.item.BatteryModuleItem;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.content.item.NetworkToolItem;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.storage.StorageKind;
import java.util.ArrayList;
import java.util.List;
import dev.rackmount.core.network.NodeColor;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Item and creative tab registration. */
public final class RackmountItems {

    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Rackmount.MOD_ID);
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Rackmount.MOD_ID);

    public static final DeferredItem<BlockItem> CONTROLLER = ITEMS.registerSimpleBlockItem(RackmountBlocks.CONTROLLER);
    public static final DeferredItem<BlockItem> SWITCH_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.SWITCH_RACK);
    public static final DeferredItem<BlockItem> UPS_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.UPS_RACK);
    public static final DeferredItem<BlockItem> LOAD_BANK_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.LOAD_BANK_RACK);
    public static final DeferredItem<BatteryModuleItem> BATTERY_MODULE_T1 = ITEMS.registerItem("battery_module_t1",
            p -> new BatteryModuleItem(1, p), new Item.Properties().stacksTo(16));
    public static final DeferredItem<BatteryModuleItem> BATTERY_MODULE_T2 = ITEMS.registerItem("battery_module_t2",
            p -> new BatteryModuleItem(2, p), new Item.Properties().stacksTo(16));
    public static final DeferredItem<BatteryModuleItem> BATTERY_MODULE_T3 = ITEMS.registerItem("battery_module_t3",
            p -> new BatteryModuleItem(3, p), new Item.Properties().stacksTo(16));
    public static final DeferredItem<NetworkToolItem> NETWORK_TOOL = ITEMS.registerItem("network_tool",
            NetworkToolItem::new, new Item.Properties().stacksTo(1));
    public static final DeferredItem<BlockItem> STORAGE_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.STORAGE_RACK);
    public static final DeferredItem<BlockItem> TERMINAL = ITEMS.registerSimpleBlockItem(RackmountBlocks.TERMINAL);
    public static final DeferredItem<BlockItem> MACHINE_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.MACHINE_RACK);
    public static final DeferredItem<dev.rackmount.content.item.InterfaceAdapterItem> INTERFACE_ADAPTER = ITEMS.registerItem(
            "interface_adapter", dev.rackmount.content.item.InterfaceAdapterItem::new, new Item.Properties());
    public static final DeferredItem<BlockItem> SECURITY_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.SECURITY_RACK);
    public static final DeferredItem<BlockItem> ACCESS_POINT_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.ACCESS_POINT_RACK);
    public static final DeferredItem<BlockItem> ENERGY_INPUT_ADAPTER = ITEMS.registerSimpleBlockItem(RackmountBlocks.ENERGY_INPUT_ADAPTER);
    public static final DeferredItem<dev.rackmount.content.item.AccessCardItem> ACCESS_CARD = ITEMS.registerItem("access_card",
            dev.rackmount.content.item.AccessCardItem::new, new Item.Properties().stacksTo(16));
    public static final DeferredItem<dev.rackmount.content.item.TeamAccessCardItem> TEAM_ACCESS_CARD = ITEMS.registerItem(
            "team_access_card", dev.rackmount.content.item.TeamAccessCardItem::new, new Item.Properties().stacksTo(16));
    public static final DeferredItem<dev.rackmount.content.item.WirelessTerminalItem> WIRELESS_TERMINAL = ITEMS.registerItem(
            "wireless_terminal", dev.rackmount.content.item.WirelessTerminalItem::new, new Item.Properties().stacksTo(1));
    public static final DeferredItem<BlockItem> PATTERN_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.PATTERN_RACK);
    public static final DeferredItem<BlockItem> COMPUTE_RACK = ITEMS.registerSimpleBlockItem(RackmountBlocks.COMPUTE_RACK);
    public static final DeferredItem<BlockItem> PATTERN_TERMINAL = ITEMS.registerSimpleBlockItem(RackmountBlocks.PATTERN_TERMINAL);
    public static final DeferredItem<Item> BLANK_PATTERN = ITEMS.registerSimpleItem("blank_pattern", new Item.Properties());
    public static final DeferredItem<dev.rackmount.content.item.EncodedPatternItem> ENCODED_PATTERN = ITEMS.registerItem(
            "encoded_pattern", dev.rackmount.content.item.EncodedPatternItem::new, new Item.Properties().stacksTo(1));
    /** Memory Module T1-T3, then Co-processor T1-T3. */
    public static final List<DeferredItem<dev.rackmount.content.item.ComputeModuleItem>> COMPUTE_MODULES = new ArrayList<>();

    static {
        for (var kind : dev.rackmount.content.item.ComputeModuleItem.Kind.values()) {
            for (int tier = 1; tier <= 3; tier++) {
                int t = tier;
                String name = (kind == dev.rackmount.content.item.ComputeModuleItem.Kind.MEMORY ? "memory_module_t" : "coprocessor_t") + tier;
                COMPUTE_MODULES.add(ITEMS.registerItem(name, p -> new dev.rackmount.content.item.ComputeModuleItem(kind, t, p),
                        new Item.Properties().stacksTo(16)));
            }
        }
    }

    /** One item for every machine; the {@code server_type} component says which (DESIGN.md §7.1). */
    public static final DeferredItem<MachineServerItem> MACHINE_SERVER = ITEMS.registerItem("machine_server",
            MachineServerItem::new, new Item.Properties().stacksTo(1));
    /** Item Storage Server T1-T4, then Fluid, then Chemical (Mekanism) Storage Server T1-T4. */
    public static final List<DeferredItem<StorageServerItem>> STORAGE_SERVERS = new ArrayList<>();
    public static final Map<NodeColor, DeferredItem<BlockItem>> CABLES = new EnumMap<>(NodeColor.class);
    /** Storage Servers that supply water or cobblestone without end (DESIGN.md §8.2). */
    public static final DeferredItem<StorageServerItem> INFINITE_WATER_SERVER = ITEMS.registerItem(
            "infinite_water_storage_server", p -> StorageServerItem.infinite(StorageKind.FLUID,
                    () -> dev.rackmount.storage.FluidKey.of(new net.neoforged.neoforge.fluids.FluidStack(
                            net.minecraft.world.level.material.Fluids.WATER, 1)), p),
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<StorageServerItem> INFINITE_COBBLESTONE_SERVER = ITEMS.registerItem(
            "infinite_cobblestone_storage_server", p -> StorageServerItem.infinite(StorageKind.ITEM,
                    () -> dev.rackmount.storage.ItemKey.of(new ItemStack(net.minecraft.world.item.Items.COBBLESTONE)), p),
            new Item.Properties().stacksTo(1));

    /** The Chemical Storage Servers (hidden from creative tabs and recipe viewers without Mekanism). */
    public static List<Item> chemicalServers() {
        return STORAGE_SERVERS.stream().map(d -> (Item) d.get()).filter(i -> ((StorageServerItem) i).kind() == StorageKind.CHEMICAL)
                .toList();
    }

    static {
        for (StorageKind<?> kind : List.of(StorageKind.ITEM, StorageKind.FLUID, StorageKind.CHEMICAL)) {
            for (int tier = 1; tier <= 4; tier++) {
                int t = tier;
                STORAGE_SERVERS.add(ITEMS.registerItem(kind.name() + "_storage_server_t" + tier,
                        p -> new StorageServerItem(kind, t, p), new Item.Properties().stacksTo(1)));
            }
        }
    }

    static {
        for (Map.Entry<NodeColor, DeferredBlock<CableBlock>> e : RackmountBlocks.CABLES.entrySet()) {
            CABLES.put(e.getKey(), ITEMS.registerSimpleBlockItem(e.getValue(), new Item.Properties()));
        }
    }

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB = TABS.register("main",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.rackmount"))
                    .icon(() -> new ItemStack(CONTROLLER.get()))
                    .displayItems((params, output) -> {
                        output.accept(CONTROLLER.get());
                        output.accept(SWITCH_RACK.get());
                        output.accept(UPS_RACK.get());
                        output.accept(BATTERY_MODULE_T1.get());
                        output.accept(BATTERY_MODULE_T2.get());
                        output.accept(BATTERY_MODULE_T3.get());
                        output.accept(NETWORK_TOOL.get());
                        output.accept(LOAD_BANK_RACK.get());
                        output.accept(STORAGE_RACK.get());
                        output.accept(TERMINAL.get());
                        STORAGE_SERVERS.stream()
                                .filter(item -> item.get().kind() != StorageKind.CHEMICAL
                                        || dev.rackmount.storage.ChemicalBridge.get().present())
                                .forEach(item -> output.accept(item.get()));
                        output.accept(INFINITE_WATER_SERVER.get());
                        output.accept(INFINITE_COBBLESTONE_SERVER.get());
                        output.accept(MACHINE_RACK.get());
                        output.accept(INTERFACE_ADAPTER.get());
                        output.accept(ENERGY_INPUT_ADAPTER.get());
                        output.accept(SECURITY_RACK.get());
                        output.accept(ACCESS_POINT_RACK.get());
                        output.accept(ACCESS_CARD.get());
                        if (net.neoforged.fml.ModList.get().isLoaded("ftbteams")
                                || net.neoforged.fml.ModList.get().isLoaded("openpartiesandclaims")) {
                            output.accept(TEAM_ACCESS_CARD.get()); // useless without a team mod
                        }
                        output.accept(WIRELESS_TERMINAL.get());
                        output.accept(PATTERN_TERMINAL.get());
                        output.accept(PATTERN_RACK.get());
                        output.accept(COMPUTE_RACK.get());
                        output.accept(BLANK_PATTERN.get());
                        COMPUTE_MODULES.forEach(item -> output.accept(item.get()));
                        // One Machine Server per loaded type (no recipes yet, DESIGN.md §13).
                        ServerTypes.client().keySet().forEach(type ->
                                output.accept(MachineServerItem.of(MACHINE_SERVER.get(), type)));
                        CABLES.values().forEach(item -> output.accept(item.get()));
                    })
                    .build());

    private RackmountItems() {
    }
}
