package dev.rackmount.packet;

import dev.rackmount.content.menu.ControllerMenu;
import dev.rackmount.content.menu.GhostMenu;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.data.ServerTypes;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Packet registration. Handlers run on the main thread (the registrar default). Server handlers act
 * only on the Terminal the player has open, with the container id the packet names; everything
 * else is ignored.
 */
public final class RackmountPackets {

    private static final String VERSION = "7";

    private RackmountPackets() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(VERSION);
        registrar.playToClient(TerminalContentsPayload.TYPE, TerminalContentsPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null) {
                menu.applyContents(payload);
            }
        });
        registrar.playToServer(TerminalExtractPayload.TYPE, TerminalExtractPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().extract(payload.key(), payload.amount(), payload.toInventory());
            }
        });
        registrar.playToServer(TerminalFillPayload.TYPE, TerminalFillPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().fill(payload.key());
            }
        });
        registrar.playToServer(TerminalFillChemicalPayload.TYPE, TerminalFillChemicalPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().fillChemical(payload.key());
            }
        });
        registrar.playToServer(OpenWirelessPayload.TYPE, OpenWirelessPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) {
                dev.rackmount.content.item.WirelessTerminalItem.openFromKey(player);
            }
        });
        registerMachines(registrar);
        registerCrafting(registrar);
        registerViewers(registrar);
    }

    /** Recipe viewers (Phase 11) and the profiler. */
    private static void registerViewers(PayloadRegistrar registrar) {
        registrar.playToServer(PatternTransferPayload.TYPE, PatternTransferPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null) {
                menu.transfer(context.player(), payload);
            }
        });
        registrar.playToServer(GhostSlotPayload.TYPE, GhostSlotPayload.STREAM_CODEC, (payload, context) -> {
            Player player = context.player();
            if (player != null && player.containerMenu instanceof GhostMenu menu
                    && player.containerMenu.containerId == payload.containerId()
                    && payload.slot() >= 0 && payload.slot() < player.containerMenu.slots.size()) {
                menu.setGhost(payload.slot(), payload.stack());
            }
        });
        registrar.playToClient(ProfilerPayload.TYPE, ProfilerPayload.STREAM_CODEC,
                (payload, context) -> dev.rackmount.client.ClientPackets.profiler(payload));
        registrar.playToServer(ProfilerPayload.Closed.TYPE, ProfilerPayload.Closed.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) {
                dev.rackmount.world.Profiler.closed(player);
            }
        });
    }

    private static void registerCrafting(PayloadRegistrar registrar) {
        registrar.playToClient(CraftingPayloads.Craftables.TYPE, CraftingPayloads.Craftables.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null) {
                menu.applyCraftables(payload);
            }
        });
        registrar.playToClient(CraftingPayloads.Preview.TYPE, CraftingPayloads.Preview.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null) {
                menu.applyPreview(payload);
            }
        });
        registrar.playToClient(CraftingPayloads.Jobs.TYPE, CraftingPayloads.Jobs.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null) {
                menu.applyJobs(payload);
            }
        });
        registrar.playToServer(CraftingPayloads.Request.TYPE, CraftingPayloads.Request.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().requestCraft(payload.key(), payload.amount());
            }
        });
        registrar.playToServer(CraftingPayloads.Start.TYPE, CraftingPayloads.Start.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().startCraft(payload.id());
            }
        });
        registrar.playToServer(CraftingPayloads.Cancel.TYPE, CraftingPayloads.Cancel.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().cancelJob(payload.id());
            }
        });
    }

    private static void registerMachines(PayloadRegistrar registrar) {
        registrar.playToClient(GroupsPayload.TYPE, GroupsPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() != null && context.player().containerMenu instanceof ControllerMenu menu
                    && menu.containerId == payload.containerId()) {
                menu.applyView(payload);
            }
        });
        registrar.playToServer(GroupEditPayload.TYPE, GroupEditPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof ControllerMenu menu
                    && menu.containerId == payload.containerId()) {
                menu.edit(player, payload);
            }
        });
        registrar.playToServer(InterfaceStockPayload.TYPE, InterfaceStockPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player
                    && player.containerMenu instanceof dev.rackmount.content.menu.InterfaceAdapterMenu menu
                    && menu.containerId == payload.containerId()) {
                menu.edit(payload);
            }
        });
        registrar.playToClient(ServerTypesPayload.TYPE, ServerTypesPayload.STREAM_CODEC,
                (payload, context) -> ServerTypes.setClient(payload.types()));
    }

    private static TerminalMenu openTerminal(Player player, int containerId) {
        return player != null && player.containerMenu instanceof TerminalMenu menu && menu.containerId == containerId
                ? menu : null;
    }
}
