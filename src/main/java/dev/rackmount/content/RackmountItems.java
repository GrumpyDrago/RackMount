package dev.rackmount.content;

import dev.rackmount.Rackmount;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.content.item.BatteryModuleItem;
import dev.rackmount.content.item.NetworkToolItem;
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
    public static final Map<NodeColor, DeferredItem<BlockItem>> CABLES = new EnumMap<>(NodeColor.class);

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
                        CABLES.values().forEach(item -> output.accept(item.get()));
                    })
                    .build());

    private RackmountItems() {
    }
}
