package es.spectral.menu.agent;

import java.util.ArrayList;
import java.util.List;

/** Runs a task after N more frames have been rendered (Java 8 port). */
public final class AgentFrames {

    private static final List<Waiter> WAITERS = new ArrayList<>();

    private static final class Waiter {
        int left;
        final Runnable task;
        Waiter(int left, Runnable task) { this.left = left; this.task = task; }
    }

    private AgentFrames() {}

    public static void after(int frames, Runnable task) {
        WAITERS.add(new Waiter(Math.max(1, frames), task));
    }

    public static void onFrameEnd() {
        if (WAITERS.isEmpty()) return;
        List<Runnable> due = null;
        for (int i = WAITERS.size() - 1; i >= 0; i--) {
            Waiter waiter = WAITERS.get(i);
            if (--waiter.left <= 0) {
                if (due == null) due = new ArrayList<>();
                due.add(waiter.task);
                WAITERS.remove(i);
            }
        }
        if (due != null) {
            for (Runnable task : due) task.run();
        }
    }
}
