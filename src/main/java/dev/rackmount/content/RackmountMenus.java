package dev.rackmount.content;

import dev.rackmount.Rackmount;
import dev.rackmount.content.menu.StorageRackMenu;
import dev.rackmount.content.menu.TerminalMenu;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Menu (screen) types. Both carry the block position in their open packet. */
public final class RackmountMenus {

    public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, Rackmount.MOD_ID);

    public static final Supplier<MenuType<StorageRackMenu>> STORAGE_RACK =
            MENUS.register("storage_rack", () -> IMenuTypeExtension.create(StorageRackMenu::client));

    public static final Supplier<MenuType<TerminalMenu>> TERMINAL =
            MENUS.register("terminal", () -> IMenuTypeExtension.create(TerminalMenu::client));

    public static final Supplier<MenuType<dev.rackmount.content.menu.MachineRackMenu>> MACHINE_RACK =
            MENUS.register("machine_rack", () -> IMenuTypeExtension.create(dev.rackmount.content.menu.MachineRackMenu::client));

    public static final Supplier<MenuType<dev.rackmount.content.menu.ControllerMenu>> CONTROLLER =
            MENUS.register("controller", () -> IMenuTypeExtension.create(dev.rackmount.content.menu.ControllerMenu::client));

    public static final Supplier<MenuType<dev.rackmount.content.menu.InterfaceAdapterMenu>> INTERFACE_ADAPTER =
            MENUS.register("interface_adapter", () -> IMenuTypeExtension.create(dev.rackmount.content.menu.InterfaceAdapterMenu::client));

    public static final Supplier<MenuType<dev.rackmount.content.menu.SecurityRackMenu>> SECURITY_RACK =
            MENUS.register("security_rack", () -> IMenuTypeExtension.create(dev.rackmount.content.menu.SecurityRackMenu::client));

    public static final Supplier<MenuType<TerminalMenu>> PATTERN_TERMINAL =
            MENUS.register("pattern_terminal", () -> IMenuTypeExtension.create(TerminalMenu::patternClient));

    public static final Supplier<MenuType<dev.rackmount.content.menu.ModuleRackMenu>> PATTERN_RACK =
            MENUS.register("pattern_rack", () -> IMenuTypeExtension.create(dev.rackmount.content.menu.ModuleRackMenu::patternClient));

    public static final Supplier<MenuType<dev.rackmount.content.menu.ModuleRackMenu>> COMPUTE_RACK =
            MENUS.register("compute_rack", () -> IMenuTypeExtension.create(dev.rackmount.content.menu.ModuleRackMenu::computeClient));

    private RackmountMenus() {
    }
}
