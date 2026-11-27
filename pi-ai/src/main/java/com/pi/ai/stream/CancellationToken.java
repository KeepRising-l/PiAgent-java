package com.pi.ai.stream;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cooperative cancellation token mirroring Web AbortSignal semantics.
 */
public final class CancellationToken {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void cancel() {
        if (cancelled.compareAndSet(false, true)) {
            for (Runnable listener : listeners) {
                try {
                    listener.run();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public Runnable onCancel(Runnable listener) {
        if (isCancelled()) {
            listener.run();
            return () -> {
            };
        }
        listeners.add(listener);
        if (isCancelled()) {
            listeners.remove(listener);
            listener.run();
        }
        return () -> listeners.remove(listener);
    }
}
