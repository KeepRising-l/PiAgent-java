package com.pi.ai.stream;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Thread-safe push-based event stream with a completion future for the terminal result,
 * mirroring Pi's EventStream&lt;T, R&gt;.
 */
public class EventStream<T, R> implements Iterable<T> {

    private static final Object END_SENTINEL = new Object();

    private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private final CompletableFuture<R> finalResult = new CompletableFuture<>();
    private final Predicate<T> isComplete;
    private final Function<T, R> extractResult;
    private volatile boolean done = false;

    public EventStream(Predicate<T> isComplete, Function<T, R> extractResult) {
        this.isComplete = isComplete;
        this.extractResult = extractResult;
    }

    public synchronized void push(T event) {
        if (done) {
            return;
        }
        if (isComplete.test(event)) {
            done = true;
            finalResult.complete(extractResult.apply(event));
            queue.offer(event);
            queue.offer(END_SENTINEL);
        } else {
            queue.offer(event);
        }
    }

    public synchronized void end(R result) {
        if (!done) {
            done = true;
            if (result != null) {
                finalResult.complete(result);
            }
            queue.offer(END_SENTINEL);
        } else if (result != null && !finalResult.isDone()) {
            finalResult.complete(result);
        }
    }

    public CompletableFuture<R> result() {
        return finalResult;
    }

    @Override
    public Iterator<T> iterator() {
        return new Iterator<>() {
            private Object nextItem;
            private boolean ended = false;

            @Override
            public boolean hasNext() {
                if (ended) {
                    return false;
                }
                if (nextItem != null) {
                    return true;
                }
                try {
                    Object taken = queue.take();
                    if (taken == END_SENTINEL) {
                        ended = true;
                        return false;
                    }
                    nextItem = taken;
                    return true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    ended = true;
                    return false;
                }
            }

            @Override
            @SuppressWarnings("unchecked")
            public T next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                T item = (T) nextItem;
                nextItem = null;
                return item;
            }
        };
    }
}
