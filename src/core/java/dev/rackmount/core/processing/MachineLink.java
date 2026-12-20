package dev.rackmount.core.processing;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * The lock-free channel between a network's {@link Machines} and the main thread (CLAUDE.md rule
 * 2): finished ops out, immutable rack views out. Work goes in as ordinary network commands.
 *
 * @param <P> rack id (position)
 */
public final class MachineLink<P> {

    private final Queue<Machines.Completion<P>> completions = new ConcurrentLinkedQueue<>();
    private final AtomicReference<Map<P, Machines.View>> views = new AtomicReference<>(Map.of());

    /** Network thread. */
    public void complete(Machines.Completion<P> completion) {
        completions.add(completion);
    }

    /** Network thread. {@code views} must be immutable. */
    public void publish(Map<P, Machines.View> views) {
        this.views.set(views);
    }

    /** Main thread: hands every waiting completion to {@code sink}, oldest first. */
    public void drain(Consumer<Machines.Completion<P>> sink) {
        Machines.Completion<P> c;
        while ((c = completions.poll()) != null) {
            sink.accept(c);
        }
    }

    /** Any thread: the latest views. */
    public Map<P, Machines.View> views() {
        return views.get();
    }
}
