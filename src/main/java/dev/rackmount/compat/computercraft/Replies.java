package dev.rackmount.compat.computercraft;

import dan200.computercraft.api.lua.ILuaCallback;
import dan200.computercraft.api.lua.ILuaContext;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.rackmount.world.ComputerAccess;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.slf4j.Logger;

/**
 * Calls that wait for a network's thread. The Lua function starts the work as a main-thread task
 * and yields until a {@value #EVENT} event with its token arrives; the answer itself stays here on
 * the Java side, so the event carries only the token. Every started call answers exactly once:
 * a value, or an error the computer sees as a Lua error.
 */
final class Replies {

    static final String EVENT = "rackmount_reply";
    private static final Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final AtomicLong NEXT = new AtomicLong();
    private static final Map<Long, Answer> ANSWERS = new ConcurrentHashMap<>();

    private record Answer(Object[] values, String error) {
    }

    /** Starts {@code work} on the main thread; it answers through the given consumer. */
    @FunctionalInterface
    interface Work {
        void start(Consumer<Object[]> answer);
    }

    private Replies() {
    }

    static MethodResult await(IComputerAccess computer, ILuaContext context, Work work) throws LuaException {
        long token = NEXT.incrementAndGet();
        context.issueMainThreadTask(() -> {
            try {
                work.start(values -> answer(computer, token, new Answer(values, null)));
            } catch (ComputerAccess.Refused e) {
                answer(computer, token, new Answer(null, e.getMessage()));
            } catch (RuntimeException e) {
                LOGGER.error("Computer call failed", e);
                answer(computer, token, new Answer(null, "internal error: " + e));
            }
            return null;
        });
        return MethodResult.pullEvent(EVENT, new Waiter(token));
    }

    private static void answer(IComputerAccess computer, long token, Answer answer) {
        ANSWERS.put(token, answer);
        try {
            computer.queueEvent(EVENT, token);
        } catch (RuntimeException e) {
            ANSWERS.remove(token); // the computer went away (NotAttachedException): nobody waits
        }
    }

    /** Answers not yet picked up (tests). */
    static int pending() {
        return ANSWERS.size();
    }

    private record Waiter(long token) implements ILuaCallback {
        @Override
        public MethodResult resume(Object[] args) throws LuaException {
            if (args.length < 2 || !(args[1] instanceof Number n) || n.longValue() != token) {
                return MethodResult.pullEvent(EVENT, this); // another call's answer: keep waiting
            }
            Answer a = ANSWERS.remove(token);
            if (a == null) {
                throw new LuaException("no answer");
            }
            if (a.error() != null) {
                throw new LuaException(a.error());
            }
            return MethodResult.of(a.values());
        }
    }
}
