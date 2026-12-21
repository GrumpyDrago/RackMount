package dev.rackmount.content;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.UpsRackBlockEntity;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.world.NetworkManager;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;

/** Chat messages about racks and power. Server side only. */
public final class RackMessages {

    private RackMessages() {
    }

    public static Component onOff(boolean on) {
        return Component.translatable(on ? "message.rackmount.on" : "message.rackmount.off");
    }

    public static Component status(RackStatus status) {
        return Component.translatable("status.rackmount." + status.getSerializedName());
    }

    public static void rackInfo(Player player, BlockState state, RackBlockEntity rack) {
        RackStatus status = rack instanceof dev.rackmount.content.blockentity.CableBlockEntity cable ? cable.status()
                : state.hasProperty(RackStatus.PROPERTY) ? state.getValue(RackStatus.PROPERTY) : RackStatus.OFFLINE;
        player.displayClientMessage(Component.translatable("message.rackmount.rack.info",
                state.getBlock().getName(), status(status), rack.priority(), onOff(rack.critical()),
                rack.draw(), rack.ports()), false);
    }

    public static void upsInfo(Player player, UpsRackBlockEntity ups) {
        player.displayClientMessage(Component.translatable("message.rackmount.ups.info",
                ups.modules().size(), RackmountConfig.UPS_MODULE_SLOTS.get(), ups.capacity()), false);
    }

    public static void power(Player player, NetworkManager manager, BlockPos controller) {
        Optional<PowerSnapshot<BlockPos>> power = manager.power(controller);
        if (power.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.rackmount.controller.not_running"), false);
            return;
        }
        PowerSnapshot<BlockPos> p = power.get();
        player.displayClientMessage(Component.translatable("message.rackmount.controller.power",
                status(p.online() ? RackStatus.ONLINE : RackStatus.NO_POWER), p.stored(), p.capacity(), p.draw()), false);
    }
}