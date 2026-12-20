package dev.rackmount.core.processing;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The Machine Racks of one network (DESIGN.md §7.4, §6.3): progress, sleep and draw. Owned by the
 * network's thread (CLAUDE.md rule 2). It never touches items: the main thread looks up recipes,
 * tells each rack what it can do ({@link Work}), and applies the {@link Completion}s this class
 * reports, checking the items again when it does (CLAUDE.md rules 1, 5).
 *
 * <p>Per tick: {@link #draws()} says what each rack wants to draw, the power pool decides what runs,
 * then {@link #advance} moves the powered racks on. A rack runs while it has work and fewer ops
 * waiting to be applied than its work allows ({@code maxOps}). Completions within one tick are
 * reported together.
 *
 * <p>Sleep: a rack set to auto sleep that could not run for {@code sleepAfterTicks} sleeps and draws
 * {@code sleepIdleFraction} of its idle draw. When work arrives it first wakes for
 * {@code wakeTicks}, drawing its full idle draw, then runs.
 *
 * @param <P> rack id (position)
 */
public final class Machines<P> {

    /** Sleep and speed settings from config (DESIGN.md §11). */
    public record Settings(int sleepAfterTicks, double sleepIdleFraction, int wakeTicks, double speed) {
        public Settings {
            if (sleepAfterTicks < 0 || wakeTicks < 0 || sleepIdleFraction < 0 || sleepIdleFraction > 1 || speed <= 0) {
                throw new IllegalArgumentException("bad machine settings");
            }
        }

        public static Settings defaults() {
            return new Settings(600, 0.1, 40, 1.0);
        }
    }

    /**
     * What a rack can do now, from the main thread.
     *
     * @param version    increases with every new work for the rack; completions carry it
     * @param token      identifies the recipe; progress is kept when new work has the same token
     * @param duration   ticks per op at speed 1 (at least 1)
     * @param maxOps     ops the rack's items allow right now (0: it waits)
     * @param idleDraw   draw while powered, always
     * @param activeDraw extra draw while running
     */
    public record Work(long version, long token, int duration, int maxOps, long idleDraw, long activeDraw) {
        public Work {
            if (duration < 1 || maxOps < 0 || idleDraw < 0 || activeDraw < 0) {
                throw new IllegalArgumentException("bad work: " + duration + "/" + maxOps + "/" + idleDraw + "/" + activeDraw);
            }
        }
    }

    /** {@code ops} operations of the work with {@code version}/{@code token} finished. */
    public record Completion<P>(P rack, long version, long token, int ops) {
    }

    public enum Status {
        /** No work, or the work allows no op now (inputs missing, outputs full). */
        IDLE,
        RUNNING,
        SLEEPING,
        WAKING,
        NO_POWER
    }

    /** What the main thread shows for a rack. {@code progress} is 0..1. */
    public record View(Status status, double progress, long version) {
    }

    private static final class Machine {
        Work work;
        long idleDraw;
        boolean autoSleep = true;
        double progress;
        int pending;
        int idleTicks;
        boolean sleeping;
        int wakeLeft;
        Status status = Status.IDLE;

        boolean canRun() {
            return work != null && pending < work.maxOps();
        }

        long idle() {
            return work != null ? work.idleDraw() : idleDraw;
        }
    }

    private final Map<P, Machine> machines = new LinkedHashMap<>();
    private Settings settings = Settings.defaults();

    public void configure(Settings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    public Settings settings() {
        return settings;
    }

    /** A Machine Rack joined (or its settings changed). {@code idleDraw} applies while it has no work. */
    public void add(P rack, long idleDraw, boolean autoSleep) {
        Machine m = machines.computeIfAbsent(rack, k -> new Machine());
        m.idleDraw = Math.max(0, idleDraw);
        m.autoSleep = autoSleep;
        if (!autoSleep && m.sleeping) {
            m.sleeping = false;
            m.wakeLeft = 0;
        }
    }

    public void remove(P rack) {
        machines.remove(rack);
    }

    public boolean contains(P rack) {
        return machines.containsKey(rack);
    }

    public int size() {
        return machines.size();
    }

    /**
     * New work for {@code rack} (null: nothing to do). Ops already reported are forgotten: the main
     * thread computed {@code maxOps} after applying them. Progress survives only the same recipe.
     */
    public void setWork(P rack, Work work) {
        Machine m = machines.get(rack);
        if (m == null) {
            return;
        }
        if (work == null || m.work == null || m.work.token() != work.token()) {
            m.progress = 0;
        }
        if (work != null && m.progress > work.duration()) {
            m.progress = work.duration();
        }
        m.work = work;
        m.pending = 0;
    }

    /** What each rack wants to draw this tick, decided before the power pool runs. */
    public Map<P, Long> draws() {
        Map<P, Long> draws = new HashMap<>();
        machines.forEach((rack, m) -> draws.put(rack, draw(m)));
        return draws;
    }

    private long draw(Machine m) {
        long idle = m.idle();
        if (m.sleeping && m.wakeLeft == 0) {
            if (!m.canRun()) {
                return (long) Math.ceil(idle * settings.sleepIdleFraction());
            }
            return idle; // starts waking this tick
        }
        if (m.wakeLeft > 0 || !m.canRun()) {
            return idle;
        }
        return idle + m.work.activeDraw();
    }

    /** One network tick, after the power pool decided what runs. Reports finished ops to {@code out}. */
    public void advance(Predicate<P> powered, Consumer<Completion<P>> out) {
        machines.forEach((rack, m) -> {
            if (!powered.test(rack)) {
                m.status = Status.NO_POWER;
                return;
            }
            boolean canRun = m.canRun();
            if (m.sleeping) {
                if (m.wakeLeft == 0) {
                    if (!canRun) {
                        m.status = Status.SLEEPING;
                        return;
                    }
                    m.wakeLeft = Math.max(1, settings.wakeTicks());
                }
                m.status = Status.WAKING;
                if (--m.wakeLeft == 0) {
                    m.sleeping = false;
                }
                return;
            }
            if (!canRun) {
                if (m.work == null) {
                    m.progress = 0;
                }
                m.status = Status.IDLE;
                if (m.autoSleep && ++m.idleTicks >= settings.sleepAfterTicks()) {
                    m.sleeping = true;
                    m.idleTicks = 0;
                    m.status = Status.SLEEPING;
                }
                return;
            }
            m.idleTicks = 0;
            m.status = Status.RUNNING;
            Work w = m.work;
            m.progress += settings.speed();
            int ops = 0;
            while (m.progress >= w.duration() && m.pending < w.maxOps()) {
                m.progress -= w.duration();
                m.pending++;
                ops++;
            }
            if (m.pending >= w.maxOps()) {
                m.progress = 0; // no further op may start until new work arrives
            }
            if (ops > 0) {
                out.accept(new Completion<>(rack, w.version(), w.token(), ops));
            }
        });
    }

    /** Immutable view of every rack, for the main thread. */
    public Map<P, View> views() {
        Map<P, View> views = new HashMap<>();
        machines.forEach((rack, m) -> views.put(rack, new View(m.status,
                m.work == null ? 0 : Math.min(1.0, m.progress / m.work.duration()),
                m.work == null ? -1 : m.work.version())));
        return Map.copyOf(views);
    }
}
