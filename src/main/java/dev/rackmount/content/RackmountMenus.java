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

    private RackmountMenus() {
    }
}
