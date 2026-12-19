package com.flower.eventbus;

import javax.annotation.Nullable;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Multiplexes many futures into one wait, like {@code select}/{@code epoll}: register futures of any type
 * (e.g. {@link PushToPollAdapter#poll} results), then {@link #next()} returns a future that completes with
 * the first of them to fire.
 *
 * <p>A registered future "fires" when it completes in any way (normally, exceptionally or cancelled).
 * It is then delivered once, identified by the future instance itself, and is no longer registered: the
 * consumer re-registers a fresh future (e.g. the next poll) when it wants more.
 *
 * <p>Fired futures are delivered in firing order. Results are completed outside the bus lock, so
 * consumer callbacks may freely call back into the bus.
 *
 * <p>The bus serves a single consumer: at most one {@code next()} result may be pending at a time, and
 * calling {@code next()} while one is pending throws {@link IllegalStateException}. This fails fast on an
 * accidental second consumer; handing out the pending result again would instead let its holders silently
 * share cancellation and each process the same fired future. A new call is allowed once the pending result
 * has completed or been cancelled; cancelling loses no events, as anything that fires stays queued for the
 * next call.
 *
 * <p>{@link #next(Duration)} waits with a timeout. Its timer runs on the scheduler given to the constructor (the
 * Flow's scheduler for a bus injected with {@code @EventBus}), or on the JDK's shared delay thread if none.
 *
 * <p>The bus owns no resources: to stop, cancel the pending result (if any) and drop the bus.
 *
 * <p>Similar designs that multiplex futures:
 * <ul>
 *   <li>Rust {@code futures::stream::FuturesUnordered}: futures pushed dynamically, {@code next()} yields
 *       them in completion order;</li>
 *   <li>Rust Tokio {@code JoinSet}: tasks added dynamically, {@code join_next()} yields them in completion
 *       order.</li>
 * </ul>
 */
public final class FlowEventBus {
    private static final CompletableFuture<?> ABSENT = new CompletableFuture<>();

    private final ReentrantLock lock = new ReentrantLock();
    private final Set<CompletableFuture<?>> registered = new HashSet<>();
    /** Fired but not yet delivered, in firing order; never holds duplicates, as firing unregisters. */
    private final Deque<CompletableFuture<?>> fired = new ArrayDeque<>();
    @Nullable private Pending pending;
    @Nullable private final ScheduledExecutorService scheduler;
    /** Test-only hook invoked outside {@link #lock} right before completing a pending waiter. */
    @Nullable private final Runnable beforeDeliver;

    /** A bus whose {@link #next(Duration)} timeouts run on the JDK's shared delay thread. */
    public FlowEventBus() {
        this(null, null);
    }

    /**
     * A bus whose {@link #next(Duration)} timeouts run on {@code scheduler}. Enable remove-on-cancel on it (see
     * {@link java.util.concurrent.ScheduledThreadPoolExecutor#setRemoveOnCancelPolicy}) so cancelled timeouts don't
     * stay queued until their delay expires.
     */
    public FlowEventBus(ScheduledExecutorService scheduler) {
        this(Objects.requireNonNull(scheduler), null);
    }

    FlowEventBus(@Nullable ScheduledExecutorService scheduler, @Nullable Runnable beforeDeliver) {
        this.scheduler = scheduler;
        this.beforeDeliver = beforeDeliver;
    }

    /**
     * Watches {@code future}; it is delivered by {@link #next()} once it fires (immediately if it's
     * already done). Registering a future that is already registered, or fired and not yet delivered, has no
     * effect: it is delivered once.
     */
    public void register(CompletableFuture<?> future) {
        Objects.requireNonNull(future);
        lock.lock();
        try {
            // A future out for delivery to a waiter that has finished meanwhile is back in fired after this
            settlePendingLocked();
            boolean outForDelivery = pending != null && pending.inFlight == future;
            if (outForDelivery || fired.contains(future) || !registered.add(future)) {
                return;
            }
        } finally {
            lock.unlock();
        }
        // Outside the lock: runs synchronously if the future is already done.
        CompletableFuture<?> unused = future.whenComplete((result, error) -> onFired(future));
    }

    /**
     * Stops watching {@code future}, also dropping it if it fired but wasn't delivered yet. Returns
     * whether it was registered or awaiting delivery.
     *
     * <p>Once the pending result has completed, e.g. by its timeout or cancellation, nothing unregistered
     * after that is delivered: not even a future that was being delivered to it, whose delivery failed, or is
     * about to. Only while the pending result is still incomplete may a future being delivered right now
     * (taken off the queue) still reach it; this then returns {@code false}. A single consumer, unregistering
     * in its continuation of a completed result, never sees that.
     */
    public boolean unregister(CompletableFuture<?> future) {
        lock.lock();
        try {
            // A future out for delivery to a waiter that has finished meanwhile goes back to fired, so it's
            // found there, rather than requeued after this call by the failed delivery
            settlePendingLocked();
            boolean wasRegistered = registered.remove(future);
            boolean wasFired = fired.remove(future);
            return wasRegistered || wasFired;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Completes with the earliest fired future not yet delivered.
     *
     * @throws IllegalStateException if a {@code next()} result is still pending
     */
    // next() returns a future of a future, which Error Prone flags on whenComplete.
    @SuppressWarnings("FutureReturnValueIgnored")
    public CompletableFuture<CompletableFuture<?>> next() {
        CompletableFuture<CompletableFuture<?>> result = new CompletableFuture<>();
        park(new DirectPending(result));
        if (!result.isDone()) {
            result.whenComplete((value, error) -> settlePending());
        }
        return result;
    }

    /**
     * Like {@link #next()}, but gives up after {@code timeout}: completes with the earliest fired future not yet
     * delivered, or with an empty {@code Optional} if none fires within {@code timeout}. A future that fires
     * after the timeout isn't lost: it stays queued for the next call. With a zero timeout, completes right away
     * with a future that has already fired, if any.
     *
     * <p>Counts as the pending result, like {@link #next()}, until it completes. Cancelling it gives up waiting,
     * losing no events.
     *
     * @throws IllegalArgumentException if {@code timeout} is negative
     * @throws IllegalStateException if a {@code next()} result is still pending
     */
    public CompletableFuture<Optional<CompletableFuture<?>>> next(Duration timeout) {
        Objects.requireNonNull(timeout);
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("Timeout can't be negative: " + timeout);
        }
        if (timeout.isZero()) {
            return pollNow();
        }
        long nanos = saturatedNanos(timeout);

        CompletableFuture<Optional<CompletableFuture<?>>> result = new CompletableFuture<>();
        park(new TimedPending(result));
        if (result.isDone()) {
            return result;
        }

        if (scheduler == null) {
            CompletableFuture<?> unusedTimeout =
                result.completeOnTimeout(Optional.empty(), nanos, TimeUnit.NANOSECONDS)
                    .whenComplete((value, error) -> settlePending());
        } else {
            Runnable onTimeout = () -> result.complete(Optional.empty());
            ScheduledFuture<?> timer;
            try {
                timer = scheduler.schedule(onTimeout, nanos, TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException e) {
                if (result.completeExceptionally(e)) {
                    settlePending();
                }
                return result;
            }
            CompletableFuture<?> unusedCleanup = result.whenComplete((value, error) -> {
                timer.cancel(false);
                settlePending();
            });
        }
        return result;
    }

    private CompletableFuture<Optional<CompletableFuture<?>>> pollNow() {
        lock.lock();
        try {
            settlePendingLocked();
            if (pending != null) {
                throw new IllegalStateException("A next() result is already pending");
            }
            return CompletableFuture.completedFuture(Optional.ofNullable(fired.pollFirst()));
        } finally {
            lock.unlock();
        }
    }

    private void park(Pending waiter) {
        lock.lock();
        try {
            settlePendingLocked();
            if (pending != null) {
                throw new IllegalStateException("A next() result is already pending");
            }
            pending = waiter;
        } finally {
            lock.unlock();
        }
        dispatch();
    }

    private void settlePending() {
        lock.lock();
        try {
            settlePendingLocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Clears {@link #pending} if it has finished. If a future was out for delivery to it when something else
     * (cancellation, timeout) completed it first, puts that future back at the front of {@link #fired} now so
     * a subsequent {@code next()} cannot skip ahead of it. Call with {@link #lock} held.
     */
    private void settlePendingLocked() {
        if (pending == null || !pending.isDone()) {
            return;
        }
        CompletableFuture<?> inFlight = pending.inFlight;
        if (inFlight != null) {
            boolean wasDelivered = pending.delivered(inFlight);
            pending.inFlight = null;
            if (!wasDelivered) {
                fired.addFirst(inFlight);
            }
        }
        pending = null;
    }

    private static long saturatedNanos(Duration timeout) {
        try {
            return timeout.toNanos();
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private void onFired(CompletableFuture<?> future) {
        lock.lock();
        try {
            // Unregistered meanwhile: not ours to deliver.
            if (!registered.remove(future)) {
                return;
            }
            fired.addLast(future);
        } finally {
            lock.unlock();
        }
        dispatch();
    }

    /**
     * If a result is pending and something has fired, hands the earliest fired future to it. Completes
     * outside the lock; if the consumer cancelled or timed out the result meanwhile, the future goes back
     * to the front of the queue before any subsequent {@code next()} can overtake it, unless something settled
     * the finished waiter first: {@link #settlePendingLocked} has then requeued it already, where
     * {@link #unregister} finds it.
     */
    private void dispatch() {
        while (true) {
            Pending target;
            CompletableFuture<?> first;
            lock.lock();
            try {
                settlePendingLocked();
                if (pending == null || pending.inFlight != null || fired.isEmpty()) {
                    return;
                }
                target = pending;
                first = fired.removeFirst();
                target.inFlight = first;
            } finally {
                lock.unlock();
            }
            if (beforeDeliver != null) {
                beforeDeliver.run();
            }
            boolean delivered = target.deliver(first);
            lock.lock();
            try {
                if (target.inFlight != null) {
                    target.inFlight = null;
                    if (!delivered) {
                        fired.addFirst(first);
                    }
                }
                if (pending == target) {
                    pending = null;
                }
            } finally {
                lock.unlock();
            }
            if (delivered) {
                return;
            }
            // Loop: a new next() may have been parked while this one was out for delivery.
        }
    }

    /** A pending {@link #next()} or {@link #next(Duration)} result waiting for the next fired future. */
    private abstract static class Pending {
        /** Future taken off {@link #fired} for delivery to this waiter while outside {@link #lock}. */
        @Nullable CompletableFuture<?> inFlight;

        abstract boolean isDone();

        abstract boolean deliver(CompletableFuture<?> fired);

        /** Whether {@code fired} actually won completion of this result (as opposed to cancel/timeout). */
        abstract boolean delivered(CompletableFuture<?> fired);
    }

    private static final class DirectPending extends Pending {
        private final CompletableFuture<CompletableFuture<?>> result;

        DirectPending(CompletableFuture<CompletableFuture<?>> result) {
            this.result = result;
        }

        @Override
        boolean isDone() {
            return result.isDone();
        }

        @Override
        boolean deliver(CompletableFuture<?> fired) {
            return result.complete(fired);
        }

        @Override
        boolean delivered(CompletableFuture<?> fired) {
            return !result.isCompletedExceptionally() && result.getNow(ABSENT) == fired;
        }
    }

    private static final class TimedPending extends Pending {
        private final CompletableFuture<Optional<CompletableFuture<?>>> result;

        TimedPending(CompletableFuture<Optional<CompletableFuture<?>>> result) {
            this.result = result;
        }

        @Override
        boolean isDone() {
            return result.isDone();
        }

        @Override
        boolean deliver(CompletableFuture<?> fired) {
            return result.complete(Optional.of(fired));
        }

        @Override
        boolean delivered(CompletableFuture<?> fired) {
            if (result.isCompletedExceptionally()) {
                return false;
            }
            @Nullable Optional<CompletableFuture<?>> value = result.getNow(Optional.empty());
            return value != null && value.isPresent() && value.get() == fired;
        }
    }
}
