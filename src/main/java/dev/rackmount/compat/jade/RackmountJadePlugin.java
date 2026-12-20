package dev.rackmount.compat.jade;

import dev.rackmount.Rackmount;
import dev.rackmount.content.block.AccessPointRackBlock;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.InterfaceRackBlock;
import dev.rackmount.content.block.LoadBankRackBlock;
import dev.rackmount.content.block.MachineRackBlock;
import dev.rackmount.content.block.ModuleRackBlock;
import dev.rackmount.content.block.SecurityRackBlock;
import dev.rackmount.content.block.StorageRackBlock;
import dev.rackmount.content.block.SwitchRackBlock;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.block.UpsRackBlock;
import dev.rackmount.world.BlockInfo;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import snownee.jade.api.BlockAccessor;
import snownee.jade.api.IBlockComponentProvider;
import snownee.jade.api.IServerDataProvider;
import snownee.jade.api.ITooltip;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaCommonRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;
import snownee.jade.api.config.IPluginConfig;

/**
 * Jade tooltips (DESIGN.md §12): network id and state, the Controller's size, ports, cost and
 * energy, a rack's draw and ports, a Machine Rack's status, progress and tank, a Storage Rack's
 * mounted servers. Found by Jade's annotation scan, so it is class-loaded only with Jade
 * (CLAUDE.md rule 7). The server part runs on the main thread (Jade hands requests to it).
 */
@WailaPlugin
public final class RackmountJadePlugin implements IWailaPlugin {

    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "network");

    /** Jade matches providers by class and superclasses, not interfaces: every network block. */
    private static final List<Class<? extends Block>> BLOCKS = List.of(ControllerBlock.class, CableBlock.class,
            SwitchRackBlock.class, StorageRackBlock.class, TerminalBlock.class, MachineRackBlock.class,
            InterfaceRackBlock.class, SecurityRackBlock.class, AccessPointRackBlock.class, LoadBankRackBlock.class,
            UpsRackBlock.class, ModuleRackBlock.class);

    @Override
    public void register(IWailaCommonRegistration registration) {
        for (Class<? extends Block> block : BLOCKS) {
            registration.registerBlockDataProvider(Provider.INSTANCE, block);
        }
    }

    @Override
    public void registerClient(IWailaClientRegistration registration) {
        for (Class<? extends Block> block : BLOCKS) {
            registration.registerBlockComponent(Provider.INSTANCE, block);
        }
    }

    private enum Provider implements IBlockComponentProvider, IServerDataProvider<BlockAccessor> {
        INSTANCE;

        @Override
        public ResourceLocation getUid() {
            return UID;
        }

        @Override
        public void appendServerData(CompoundTag data, BlockAccessor accessor) {
            if (accessor.getLevel() instanceof ServerLevel level) {
                BlockInfo.write(level, accessor.getPosition(), accessor.getBlockEntity(), data);
            }
        }

        @Override
        public void appendTooltip(ITooltip tooltip, BlockAccessor accessor, IPluginConfig config) {
            BlockInfo.lines(accessor.getServerData()).forEach(tooltip::add);
        }
    }
}
