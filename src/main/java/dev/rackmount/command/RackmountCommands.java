package dev.rackmount.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.storage.StorageKind;
import dev.rackmount.world.NetworkAdmin;
import dev.rackmount.world.Profiler;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.StorageRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code /rackmount} admin commands (DESIGN.md §16.5). Networks are named by the runtime id
 * {@code /rackmount networks} lists (click an id to fill in a command). Everything runs on the main
 * thread; a network's storage totals are asked of its thread and printed when they arrive.
 */
public final class RackmountCommands {

    private static final SimpleCommandExceptionType NO_NETWORK =
            new SimpleCommandExceptionType(Component.translatable("commands.rackmount.no_network"));

    private RackmountCommands() {
    }


    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("rackmount")
                .requires(RackmountCommands::allowed)
                .then(Commands.literal("networks")
                        .executes(c -> networks(c, 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(c -> networks(c, IntegerArgumentType.getInteger(c, "page")))))
                .then(Commands.literal("network")
                        .then(Commands.argument("id", LongArgumentType.longArg(1))
                                .then(Commands.literal("info").executes(RackmountCommands::info))
                                .then(Commands.literal("restart").executes(RackmountCommands::restart))
                                .then(Commands.literal("tp").executes(RackmountCommands::teleport))
                                .then(Commands.literal("jobs")
                                        .executes(RackmountCommands::jobs)
                                        .then(Commands.literal("cancel")
                                                .then(Commands.argument("job", LongArgumentType.longArg(1))
                                                        .executes(RackmountCommands::cancelJob))))))
                .then(Commands.literal("storage")
                        .then(Commands.literal("list")
                                .executes(c -> storageList(c, 1))
                                .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                        .executes(c -> storageList(c, IntegerArgumentType.getInteger(c, "page")))))
                        .then(Commands.literal("inspect")
                                .then(Commands.argument("uuid", UuidArgument.uuid())
                                        .executes(RackmountCommands::storageInspect)))
                        .then(Commands.literal("purge")
                                .then(Commands.argument("uuid", UuidArgument.uuid())
                                        .executes(RackmountCommands::storagePurge))))
                .then(Commands.literal("profiler").executes(RackmountCommands::profiler)));
    }

    private static boolean allowed(CommandSourceStack source) {
        int level;
        try {
            level = RackmountConfig.ADMIN_PERMISSION_LEVEL.get();
        } catch (IllegalStateException e) {
            level = 2; // config not loaded yet (command tree built early)
        }
        return source.hasPermission(level);
    }

    // ---- networks ------------------------------------------------------------------------------

    /** One line per network: id, where, size, ports, cost. Running networks first. */
    static int networks(CommandContext<CommandSourceStack> c, int page) {
        CommandSourceStack source = c.getSource();
        List<NetworkAdmin.Summary> all = NetworkAdmin.summaries(source.getServer());
        int size = RackmountConfig.LIST_PAGE_SIZE.get();
        int pages = Math.max(1, (all.size() + size - 1) / size);
        int p = Math.min(page, pages);
        long running = all.stream().filter(NetworkAdmin.Summary::running).count();
        source.sendSuccess(() -> Component.translatable("commands.rackmount.networks.header", all.size(), running, p, pages)
                .withStyle(ChatFormatting.GOLD), false);
        for (NetworkAdmin.Summary s : all.subList(Math.min(all.size(), (p - 1) * size), Math.min(all.size(), p * size))) {
            source.sendSuccess(() -> networkLine(s), false);
        }
        return all.size();
    }

    static MutableComponent networkLine(NetworkAdmin.Summary s) {
        BlockPos at = s.controller() != null ? s.controller() : s.origin();
        MutableComponent id = s.running()
                ? Component.literal("#" + s.id()).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/rackmount network " + s.id() + " info"))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("commands.rackmount.networks.click"))))
                : Component.literal("-").withStyle(ChatFormatting.DARK_GRAY);
        Component state = s.running()
                ? Component.translatable(s.online() ? "commands.rackmount.state.online" : "commands.rackmount.state.no_power")
                : Component.translatable("commands.rackmount.state." + s.status().name().toLowerCase(Locale.ROOT));
        return Component.translatable("commands.rackmount.networks.line", id, s.dimension().location().toString(),
                at.toShortString(), s.size(), s.portsUsed(), s.portsCapacity(), s.cost(), state);
    }

    private static NetworkAdmin.Summary network(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        return NetworkAdmin.find(c.getSource().getServer(), LongArgumentType.getLong(c, "id"))
                .orElseThrow(NO_NETWORK::create);
    }

    static int info(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack source = c.getSource();
        long id = LongArgumentType.getLong(c, "id");
        NetworkAdmin.Details d = NetworkAdmin.details(source.getServer(), id).orElseThrow(NO_NETWORK::create);
        NetworkAdmin.Summary s = d.summary();
        source.sendSuccess(() -> networkLine(s), false);
        source.sendSuccess(() -> Component.translatable("commands.rackmount.info.blocks",
                d.blocks().get(NodeKind.CABLE), d.blocks().get(NodeKind.RACK), d.blocks().get(NodeKind.SWITCH_RACK),
                s.disabledRacks()), false);
        source.sendSuccess(() -> Component.translatable("commands.rackmount.info.power", s.stored(), s.capacity(), s.cost()),
                false);
        source.sendSuccess(() -> Component.translatable("commands.rackmount.info.work", d.machines(), d.storageUnits(),
                d.terminals(), d.jobs(), d.interfaceTransfers()), false);
        source.sendSuccess(() -> Component.translatable("commands.rackmount.info.thread", s.thread(),
                millis(s.mainMeanNanos()), millis(s.ticks().meanNanos()), millis(s.ticks().peakNanos()),
                s.ticks().ticksDropped()), false);
        NetworkAdmin.storage(source.getServer(), id,
                st -> source.sendSuccess(() -> Component.translatable("commands.rackmount.info.storage",
                        st.itemUnits(), st.itemTypes(), st.items(), st.fluidUnits(), st.fluidTypes(), st.fluidMb(),
                        st.chemicalUnits(), st.chemicalTypes(), st.chemicalMb(), st.reservations()), false),
                () -> source.sendFailure(Component.translatable("commands.rackmount.no_network")));
        return 1;
    }

    static int restart(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        NetworkAdmin.Summary s = network(c);
        NetworkAdmin.restart(c.getSource().getServer(), s.id());
        c.getSource().sendSuccess(() -> Component.translatable("commands.rackmount.restarted", s.id()), true);
        return 1;
    }

    static int teleport(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer player = c.getSource().getPlayerOrException();
        NetworkAdmin.Summary s = network(c);
        ServerLevel level = NetworkAdmin.level(c.getSource().getServer(), s.id()).orElseThrow(NO_NETWORK::create);
        BlockPos at = s.controller();
        player.teleportTo(level, at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5, player.getYRot(), player.getXRot());
        c.getSource().sendSuccess(() -> Component.translatable("commands.rackmount.teleported", s.id(),
                at.toShortString()), true);
        return 1;
    }

    static int jobs(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        NetworkAdmin.Summary s = network(c);
        List<NetworkAdmin.Job> jobs = NetworkAdmin.jobs(c.getSource().getServer(), s.id()).orElse(List.of());
        c.getSource().sendSuccess(() -> Component.translatable("commands.rackmount.jobs.header", s.id(), jobs.size())
                .withStyle(ChatFormatting.GOLD), false);
        for (NetworkAdmin.Job j : jobs) {
            c.getSource().sendSuccess(() -> Component.translatable("commands.rackmount.jobs.line",
                    Component.literal("#" + j.id()).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                                    "/rackmount network " + s.id() + " jobs cancel " + j.id()))),
                    j.amount(), j.target().toStack(1).getHoverName(), j.done(), j.total(),
                    j.status(), j.requester()), false);
        }
        return jobs.size();
    }

    static int cancelJob(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        NetworkAdmin.Summary s = network(c);
        long job = LongArgumentType.getLong(c, "job");
        boolean done = NetworkAdmin.cancelJob(c.getSource().getServer(), s.id(), job).orElse(false);
        if (!done) {
            c.getSource().sendFailure(Component.translatable("commands.rackmount.jobs.none", job));
            return 0;
        }
        c.getSource().sendSuccess(() -> Component.translatable("commands.rackmount.jobs.cancelled", job, s.id()), true);
        return 1;
    }

    // ---- storage -------------------------------------------------------------------------------

    static int storageList(CommandContext<CommandSourceStack> c, int page) {
        CommandSourceStack source = c.getSource();
        StorageRegistry registry = RuntimeService.get(source.getServer()).registry();
        List<UUID> ids = registry.ids();
        int size = RackmountConfig.LIST_PAGE_SIZE.get();
        int pages = Math.max(1, (ids.size() + size - 1) / size);
        int p = Math.min(page, pages);
        long mounted = ids.stream().filter(id -> registry.checkedOutBy(id).isPresent()).count();
        source.sendSuccess(() -> Component.translatable("commands.rackmount.storage.header", ids.size(), mounted, p, pages)
                .withStyle(ChatFormatting.GOLD), false);
        for (UUID id : ids.subList(Math.min(ids.size(), (p - 1) * size), Math.min(ids.size(), p * size))) {
            source.sendSuccess(() -> storageLine(registry, id), false);
        }
        return ids.size();
    }

    private static Component storageLine(StorageRegistry registry, UUID id) {
        Optional<Long> by = registry.checkedOutBy(id);
        Component where = by.isPresent()
                ? Component.translatable("commands.rackmount.storage.mounted", by.get())
                : Component.translatable("commands.rackmount.storage.unmounted");
        String kind = registry.kind(id).map(StorageKind::name).orElse("?");
        return Component.translatable("commands.rackmount.storage.line",
                Component.literal(id.toString()).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/rackmount storage inspect " + id))),
                kind, registry.contents(id).size(), registry.storedTotal(id), where);
    }

    static int storageInspect(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack source = c.getSource();
        UUID id = UuidArgument.getUuid(c, "uuid");
        StorageRegistry registry = RuntimeService.get(source.getServer()).registry();
        if (!registry.exists(id)) {
            source.sendFailure(Component.translatable("commands.rackmount.storage.unknown", id.toString()));
            return 0;
        }
        source.sendSuccess(() -> storageLine(registry, id), false);
        List<Map.Entry<?, Long>> entries = new ArrayList<>(registry.contents(id).entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        int shown = Math.min(entries.size(), RackmountConfig.LIST_PAGE_SIZE.get());
        for (Map.Entry<?, Long> e : entries.subList(0, shown)) {
            source.sendSuccess(() -> Component.translatable("commands.rackmount.storage.entry", e.getValue(),
                    StorageKind.describe(e.getKey())), false);
        }
        if (entries.size() > shown) {
            source.sendSuccess(() -> Component.translatable("commands.rackmount.storage.more", entries.size() - shown), false);
        }
        int raw = registry.undecodable(id).size();
        if (raw > 0) {
            source.sendSuccess(() -> Component.translatable("commands.rackmount.storage.undecodable", raw), false);
        }
        return entries.size();
    }

    static int storagePurge(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack source = c.getSource();
        UUID id = UuidArgument.getUuid(c, "uuid");
        StorageRegistry registry = RuntimeService.get(source.getServer()).registry();
        if (!registry.exists(id)) {
            source.sendFailure(Component.translatable("commands.rackmount.storage.unknown", id.toString()));
            return 0;
        }
        Optional<Long> by = registry.checkedOutBy(id);
        if (by.isPresent()) {
            source.sendFailure(Component.translatable("commands.rackmount.storage.purge_mounted", id.toString(), by.get()));
            return 0;
        }
        long stored = registry.storedTotal(id);
        if (!registry.purge(id)) {
            source.sendFailure(Component.translatable("commands.rackmount.storage.purge_mounted", id.toString(), "?"));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("commands.rackmount.storage.purged", id.toString(), stored), true);
        return 1;
    }

    // ---- profiler ------------------------------------------------------------------------------

    static int profiler(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer player = c.getSource().getPlayerOrException();
        if (!player.connection.hasChannel(dev.rackmount.packet.ProfilerPayload.TYPE)) {
            c.getSource().sendFailure(Component.translatable("commands.rackmount.profiler.no_client"));
            return 0;
        }
        Profiler.open(player);
        return 1;
    }

    /** Nanoseconds as milliseconds with two decimals. */
    public static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1_000_000.0);
    }
}
