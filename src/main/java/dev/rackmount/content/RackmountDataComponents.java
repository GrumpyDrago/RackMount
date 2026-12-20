package dev.rackmount.content;

import dev.rackmount.Rackmount;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Item data components. */
public final class RackmountDataComponents {

    public static final DeferredRegister.DataComponents COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, Rackmount.MOD_ID);

    /**
     * The id of a Storage Server's contents in the storage registry (DESIGN.md §8.2). The item holds
     * only this id, never the contents (CLAUDE.md rule 6).
     */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> STORAGE_ID =
            COMPONENTS.registerComponentType("storage_id",
                    b -> b.persistent(UUIDUtil.CODEC).networkSynchronized(UUIDUtil.STREAM_CODEC));

    private RackmountDataComponents() {
    }
}
