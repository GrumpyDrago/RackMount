package dev.rackmount;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

@Mod(Rackmount.MOD_ID)
public final class Rackmount {
    public static final String MOD_ID = "rackmount";
    private static final Logger LOGGER = LogUtils.getLogger();

    public Rackmount(IEventBus modBus, ModContainer container) {
        LOGGER.info("Rackmount loaded");
    }
}
