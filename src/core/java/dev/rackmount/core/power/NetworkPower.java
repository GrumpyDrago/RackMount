package dev.rackmount.core.power;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A network's energy pool and which of its racks run (DESIGN.md §6). Owned by the network's thread
 * (CLAUDE.md rule 2); other threads talk to it through its {@link PowerLink}: energy in, immutable
 * {@link PowerSnapshot}s out.
 *
 * <p>Energy comes in only from the Controller (DESIGN.md §6.2), through the link's inbox, taken at
 * the start of each tick (or {@link #receive} directly on this thread). Each tick the
 * {@link PowerAllocator} decides what runs and its draw is taken from the pool. A rack that was shut
 * down for lack of power restarts no sooner than {@code restartDelayTicks} later, so a fluctuating
 * supply does not switch racks on and off every tick.
 *
 * <p>The pool may hold more than its capacity when capacity shrinks because part of the network
 * unloaded; it then accepts nothing until it drops below capacity. Energy is discarded only when a
 * player removes storage ({@link #removeCapacity}).
 *
 * @param <P> rack id (position)
 */
public final class NetworkPower<P> {

    /** What the main thread tells the network about its power (DESIGN.md §6, §11). */
    /** @param averageTicks ticks the input and demand rates are averaged over (DESIGN.md §6.5) */
    public record Config<P>(long capacity, long infrastructureDraw, List<PowerAllocator.Consumer<P>> consumers,
                            int restartDelayTicks, int averageTicks) {
        public Config {
            if (capacity < 0 || infrastructureDraw < 0 || restartDelayTicks < 0 || averageTicks < 1) {
                throw new IllegalArgumentException("power settings must be >= 0, averageTicks >= 1");
            }
            consumers = List.copyOf(consumers);
        }

        /** Averages over 100 ticks (the config default; tests). */
        public Config(long capacity, long infrastructureDraw, List<PowerAllocator.Consumer<P>> consumers, int restartDelayTicks) {
            this(capacity, infrastructureDraw, consumers, restartDelayTicks, 100);
        }

        public static <P> Config<P> none() {
            return new Config<>(0, 0, List.of(), 0);
        }
    }

    private final PowerLink<P> link;
    private Config<P> config;
    private Set<P> consumerIds;
    private long stored;
    private long received;
    private long wasted;
    private long lastDraw;
    private long lastDemand;
    /** {@link #received} at the last tick: what came in since is this tick's input. */
    private long receivedAtTick;
    /** Moving averages per tick (exponential, over {@code averageTicks}); NaN before the first tick. */
    private double inputAverage = Double.NaN;
    private double demandAverage = Double.NaN;
    private boolean online;
    private Set<P> powered = Set.of();
    /** Tick at which a rack was shut down for lack of power. */
    private final Map<P, Long> offSince = new HashMap<>();
    /** Draws this tick that replace the configured ones (Machine Racks, DESIGN.md §6.3). */
    private Map<P, Long> drawOverrides = Map.of();
    private long version;
    private long lastTick = Long.MIN_VALUE;

    /**
     * @param stored energy restored from the last save
     * @param link   shared with the main thread
     */
    public NetworkPower(long stored, Config<P> config, PowerLink<P> link) {
        if (stored < 0) {
            throw new IllegalArgumentException("stored must be >= 0: " + stored);
        }
        this.config = Objects.requireNonNull(config, "config");
        this.consumerIds = ids(config);
        this.stored = stored;
        this.link = Objects.requireNonNull(link, "link");
        publish();
    }

    public NetworkPower(Config<P> config) {
        this(0, config, new PowerLink<>());
    }

    /** New capacity, draws or racks. Never discards energy (see the class comment). */
    public void configure(Config<P> config) {
        this.config = Objects.requireNonNull(config, "config");
        this.consumerIds = ids(config);
        offSince.keySet().retainAll(consumerIds);
        publish();
    }

    /** Energy that came in through the Controller. Anything over capacity is lost (counted). */
    public void receive(long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0: " + amount);
        }
        received += amount;
        long room = Math.max(0, config.capacity() - stored);
        long kept = Math.min(amount, room);
        stored += kept;
        wasted += amount - kept;
        publish();
    }

    /**
     * A player removed {@code amount} of capacity (a Battery Module, a UPS Rack). Energy above the
     * smaller capacity is lost (DESIGN.md §6.2).
     */
    public void removeCapacity(long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0: " + amount);
        }
        long capacity = Math.max(0, config.capacity() - amount);
        config = new Config<>(capacity, config.infrastructureDraw(), config.consumers(), config.restartDelayTicks(),
                config.averageTicks());
        if (stored > capacity) {
            wasted += stored - capacity;
            stored = capacity;
        }
        publish();
    }

    /** Takes the energy waiting in the link's inbox. Also call before a snapshot or when stopping. */
    public void collectInbox() {
        long energy = link.inbox().getAndSet(0);
        if (energy > 0) {
            receive(energy);
        }
    }

    /**
     * Draws for the next ticks that replace the configured draw of these racks (a Machine Rack draws
     * more while it runs and less while it sleeps, DESIGN.md §6.3). Racks not in the map keep their
     * configured draw; ids that are not consumers are ignored.
     */
    public void setDraws(Map<P, Long> draws) {
        this.drawOverrides = Map.copyOf(draws);
    }

    private List<PowerAllocator.Consumer<P>> consumers() {
        if (drawOverrides.isEmpty()) {
            return config.consumers();
        }
        List<PowerAllocator.Consumer<P>> out = new ArrayList<>(config.consumers().size());
        for (PowerAllocator.Consumer<P> c : config.consumers()) {
            Long draw = drawOverrides.get(c.id());
            out.add(draw == null || draw == c.draw() ? c
                    : new PowerAllocator.Consumer<>(c.id(), Math.max(0, draw), c.priority(), c.critical(), c.addedAt()));
        }
        return out;
    }

    /** One network tick: take incoming energy, decide what runs and pay for it. */
    public void tick(long tick) {
        collectInbox();
        lastTick = tick;
        Set<P> before = powered;
        List<PowerAllocator.Consumer<P>> consumers = consumers();
        long demand = config.infrastructureDraw();
        for (PowerAllocator.Consumer<P> c : consumers) {
            demand += c.draw();
        }
        lastDemand = demand;
        long input = received - receivedAtTick;
        receivedAtTick = received;
        inputAverage = average(inputAverage, input);
        demandAverage = average(demandAverage, demand);
        PowerAllocator.Plan<P> plan = PowerAllocator.plan(stored, config.infrastructureDraw(), consumers,
                id -> before.contains(id) || mayRestart(id, tick));
        stored -= plan.draw();
        lastDraw = plan.draw();
        for (P id : before) {
            if (!plan.powered().contains(id) && consumerIds.contains(id)) {
                offSince.put(id, tick);
            }
        }
        for (P id : plan.powered()) {
            offSince.remove(id);
        }
        boolean changed = plan.online() != online || !plan.powered().equals(before);
        online = plan.online();
        powered = changed ? plan.powered() : before;
        if (changed) {
            version++;
        }
        publish();
    }

    private double average(double average, long value) {
        return Double.isNaN(average) ? value : average + (value - average) / config.averageTicks();
    }

    private static long rate(double average) {
        return Double.isNaN(average) ? 0 : Math.round(average);
    }

    private boolean mayRestart(P id, long tick) {
        Long since = offSince.get(id);
        return since == null || tick - since >= config.restartDelayTicks();
    }

    private static <P> Set<P> ids(Config<P> config) {
        Set<P> ids = new HashSet<>();
        for (PowerAllocator.Consumer<P> c : config.consumers()) {
            ids.add(c.id());
        }
        return ids;
    }

    private void publish() {
        link.publish(new PowerSnapshot<>(version, online, stored, config.capacity(), received, wasted, lastDraw,
                lastDemand, rate(inputAverage), rate(demandAverage), powered, lastTick));
    }

    // ---- network-thread queries -----------------------------------------------------------------

    public boolean online() {
        return online;
    }

    public boolean isPowered(P id) {
        return online && powered.contains(id);
    }

    public long stored() {
        return stored;
    }

    public long capacity() {
        return config.capacity();
    }

    public Config<P> config() {
        return config;
    }

    public PowerLink<P> link() {
        return link;
    }

    /** Latest published snapshot. */
    public PowerSnapshot<P> gauge() {
        return link.snapshot();
    }
}
