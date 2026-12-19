package com.flower.eventbus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Delayed;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// next() returns a future of a future, which Error Prone flags wherever the outer one is used inline.
@SuppressWarnings("FutureReturnValueIgnored")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
class FlowEventBusTest {
    final FlowEventBus bus = new FlowEventBus();

    @Test
    void nextCompletesWhenFirstRegisteredFutureFires() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        bus.register(a);
        bus.register(b);

        CompletableFuture<CompletableFuture<?>> next = bus.next();
        assertFalse(next.isDone());
        b.complete("b");
        assertSame(b, next.join());
    }

    @Test
    void deliversOneAtATimeInFiringOrder() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        CompletableFuture<String> c = new CompletableFuture<>();
        bus.register(a);
        bus.register(b);
        bus.register(c);
        c.complete("c");
        a.complete("a");

        assertSame(c, bus.next().join());
        assertSame(a, bus.next().join());
        assertFalse(bus.next().isDone());
    }

    @Test
    void firedFutureIsDeliveredOnceAndMustBeReRegistered() {
        CompletableFuture<String> a = CompletableFuture.completedFuture("a");
        bus.register(a);
        assertSame(a, bus.next().join());
        CompletableFuture<CompletableFuture<?>> pending = bus.next();
        assertFalse(pending.isDone());

        // Re-registering watches it again; being done, it fires immediately.
        bus.register(a);
        assertSame(a, pending.join());
        assertFalse(bus.next().isDone());
    }

    @Test
    void registeringTwiceIsNoOp() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        bus.register(a);
        a.complete("a");
        assertSame(a, bus.next().join());
        assertFalse(bus.next().isDone());
    }

    @Test
    void exceptionalAndCancelledCompletionsCountAsFired() {
        CompletableFuture<String> failed = new CompletableFuture<>();
        CompletableFuture<String> cancelled = new CompletableFuture<>();
        bus.register(failed);
        bus.register(cancelled);
        failed.completeExceptionally(new IllegalStateException("boom"));
        cancelled.cancel(false);
        assertSame(failed, bus.next().join());
        assertSame(cancelled, bus.next().join());
    }

    @Test
    void unregisteredFutureIsNotDelivered() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        bus.register(a);
        bus.register(b);
        assertTrue(bus.unregister(a));
        a.complete("a");
        b.complete("b");
        assertSame(b, bus.next().join());

        // Fired but undelivered futures can be unregistered too.
        CompletableFuture<String> c = new CompletableFuture<>();
        bus.register(c);
        c.complete("c");
        assertTrue(bus.unregister(c));
        assertFalse(bus.next().isDone());
    }

    @Test
    void registeringAFiredUndeliveredFutureAgainQueuesItOnce() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        a.complete("a");
        // Fired and queued, so no longer registered: registering it again must not queue it twice
        bus.register(a);
        assertSame(a, bus.next().join());
        assertFalse(bus.next().isDone());
    }

    @Test
    void registeringAFutureOutForDeliveryAgainQueuesItOnce() throws Exception {
        ExecutorService producers = Executors.newSingleThreadExecutor();
        try {
            SuspendedDelivery suspended = new SuspendedDelivery();
            FlowEventBus suspendedBus = new FlowEventBus(null, suspended.hook);
            CompletableFuture<String> a = new CompletableFuture<>();
            suspendedBus.register(a);
            CompletableFuture<Optional<CompletableFuture<?>>> wait = suspendedBus.next(Duration.ofSeconds(10));
            Future<?> producer = producers.submit(() -> a.complete("a"));
            suspended.awaitEntered();

            // The timeout wins while 'a' is out for delivery, and the consumer waits for it again
            assertTrue(wait.complete(Optional.empty()));
            suspendedBus.register(a);
            suspended.releaseAndAwait(producer);

            assertEquals(Optional.of(a), get(suspendedBus.next(Duration.ZERO)));
            assertEquals(Optional.empty(), get(suspendedBus.next(Duration.ZERO)));
        } finally {
            producers.shutdownNow();
        }
    }

    /**
     * A future out for delivery when the timeout wins, then unregistered by the consumer, as it abandons the
     * operation it timed out on: the failed delivery must not requeue it for a later wait. The consumer unregisters
     * in its continuation on the wait, which runs before the bus's own callback on it.
     */
    @Test
    void unregisteringAFutureWhoseDeliveryLostToTheTimeoutDropsIt() throws Exception {
        ExecutorService producers = Executors.newSingleThreadExecutor();
        try {
            SuspendedDelivery suspended = new SuspendedDelivery();
            FlowEventBus suspendedBus = new FlowEventBus(null, suspended.hook);
            CompletableFuture<String> operation = new CompletableFuture<>();
            suspendedBus.register(operation);
            CompletableFuture<Optional<CompletableFuture<?>>> wait = suspendedBus.next(Duration.ofSeconds(10));
            Future<?> producer = producers.submit(() -> operation.complete("late"));
            suspended.awaitEntered();

            AtomicBoolean unregistered = new AtomicBoolean();
            CompletableFuture<?> continuation =
                wait.thenRun(() -> unregistered.set(suspendedBus.unregister(operation)));
            assertTrue(wait.complete(Optional.empty()));
            assertTrue(continuation.isDone());
            assertTrue(unregistered.get(), "the future out for delivery wasn't found");
            suspended.releaseAndAwait(producer);

            assertEquals(Optional.empty(), get(suspendedBus.next(Duration.ZERO)));
        } finally {
            producers.shutdownNow();
        }
    }

    /** The same, when the consumer cancelled its wait instead. */
    @Test
    void unregisteringAFutureWhoseDeliveryLostToCancellationDropsIt() throws Exception {
        ExecutorService producers = Executors.newSingleThreadExecutor();
        try {
            SuspendedDelivery suspended = new SuspendedDelivery();
            FlowEventBus suspendedBus = new FlowEventBus(null, suspended.hook);
            CompletableFuture<String> operation = new CompletableFuture<>();
            suspendedBus.register(operation);
            CompletableFuture<CompletableFuture<?>> wait = suspendedBus.next();
            Future<?> producer = producers.submit(() -> operation.complete("late"));
            suspended.awaitEntered();

            AtomicBoolean unregistered = new AtomicBoolean();
            CompletableFuture<?> continuation =
                wait.whenComplete((fired, error) -> unregistered.set(suspendedBus.unregister(operation)));
            assertTrue(wait.cancel(false));
            assertTrue(continuation.isDone());
            assertTrue(unregistered.get(), "the future out for delivery wasn't found");
            suspended.releaseAndAwait(producer);

            assertEquals(Optional.empty(), get(suspendedBus.next(Duration.ZERO)));
        } finally {
            producers.shutdownNow();
        }
    }

    /** Unregistering after a delivery that won changes nothing: the future was delivered, once. */
    @Test
    void unregisteringAfterADeliveryThatWonFindsNothing() throws Exception {
        ExecutorService producers = Executors.newSingleThreadExecutor();
        try {
            SuspendedDelivery suspended = new SuspendedDelivery();
            FlowEventBus suspendedBus = new FlowEventBus(null, suspended.hook);
            CompletableFuture<String> operation = new CompletableFuture<>();
            suspendedBus.register(operation);
            CompletableFuture<Optional<CompletableFuture<?>>> wait = suspendedBus.next(Duration.ofSeconds(10));
            Future<?> producer = producers.submit(() -> operation.complete("in time"));
            suspended.awaitEntered();
            suspended.releaseAndAwait(producer);

            assertEquals(Optional.of(operation), get(wait));
            assertFalse(suspendedBus.unregister(operation));
            assertEquals(Optional.empty(), get(suspendedBus.next(Duration.ZERO)));
        } finally {
            producers.shutdownNow();
        }
    }

    @Test
    void onlyOnePendingNextAtATime() {
        CompletableFuture<CompletableFuture<?>> pending = bus.next();
        assertThrows(IllegalStateException.class, bus::next);
        assertTrue(pending.cancel(false));
        assertFalse(bus.next().isDone());
    }

    @Test
    void cancellingPendingNextLosesNoEvents() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        assertTrue(bus.next().cancel(false));
        a.complete("a");
        assertSame(a, bus.next().join());
    }

    @Test
    void consumerCallbackCanReEnterBus() {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        bus.register(a);
        List<CompletableFuture<?>> seen = new ArrayList<>();
        CompletableFuture<?> unused = bus.next().thenAccept(fired -> {
            seen.add(fired);
            bus.register(b);
            CompletableFuture<?> unused2 = bus.next().thenAccept(seen::add);
        });
        a.complete("a");
        b.complete("b");
        assertEquals(List.of(a, b), seen);
    }

    @Test
    void eventLoopOverPushToPollAdapters() throws Exception {
        FlowEventBus loop = new FlowEventBus();
        PushToPollAdapter<String> btc = new PushToPollAdapter<>(10);
        PushToPollAdapter<String> eth = new PushToPollAdapter<>(10);
        CompletableFuture<List<Pollable.Update<String>>> btcPoll = btc.poll(0);
        CompletableFuture<List<Pollable.Update<String>>> ethPoll = eth.poll(0);
        loop.register(btcPoll);
        loop.register(ethPoll);

        CompletableFuture<CompletableFuture<?>> next = loop.next();
        eth.accept("eth-1");
        assertSame(ethPoll, next.get(1, TimeUnit.SECONDS));
        assertEquals("eth-1", ethPoll.join().get(0).value());

        // Re-register the next ETH poll; BTC is still registered from before.
        loop.register(eth.poll(ethPoll.join().get(0).updateNo()));
        btc.accept("btc-1");
        assertSame(btcPoll, loop.next().get(1, TimeUnit.SECONDS));
    }

    @Test
    void concurrentFiringDeliversEveryFutureExactlyOnce() throws Exception {
        int count = 5000;
        List<CompletableFuture<String>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            CompletableFuture<String> future = new CompletableFuture<>();
            futures.add(future);
            bus.register(future);
        }
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int offset = t;
            Thread thread = new Thread(() -> {
                for (int i = offset; i < count; i += 4) {
                    futures.get(i).complete("v" + i);
                }
            });
            thread.start();
            threads.add(thread);
        }
        Set<CompletableFuture<?>> seen = new HashSet<>();
        int received = 0;
        while (received < count) {
            assertTrue(seen.add(bus.next().get(5, TimeUnit.SECONDS)));
            received++;
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(count, seen.size());
    }

    // ---------------- next(Duration timeout) ----------------

    @Test
    void nextWithTimeoutDeliversWhatFiresInTime() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        CompletableFuture<Optional<CompletableFuture<?>>> next = bus.next(Duration.ofSeconds(10));
        assertFalse(next.isDone());
        a.complete("a");
        assertEquals(Optional.of(a), get(next));
    }

    @Test
    void zeroTimeoutReturnsWhatHasAlreadyFired() {
        CompletableFuture<String> a = CompletableFuture.completedFuture("a");
        bus.register(a);
        CompletableFuture<Optional<CompletableFuture<?>>> next = bus.next(Duration.ZERO);
        assertTrue(next.isDone());
        assertEquals(Optional.of(a), get(next));

        CompletableFuture<Optional<CompletableFuture<?>>> empty = bus.next(Duration.ZERO);
        assertTrue(empty.isDone());
        assertEquals(Optional.empty(), get(empty));

        CompletableFuture<CompletableFuture<?>> pending = bus.next();
        assertThrows(IllegalStateException.class, () -> bus.next(Duration.ZERO));
        pending.cancel(false);
    }

    @Test
    void nextWithTimeoutCompletesEmptyWhenNothingFires() {
        bus.register(new CompletableFuture<String>());
        long start = System.nanoTime();
        assertEquals(Optional.empty(), get(bus.next(Duration.ofMillis(50))));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 45);
    }

    @Test
    void futureFiringAfterTheTimeoutIsDeliveredByTheNextCall() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        assertEquals(Optional.empty(), get(bus.next(Duration.ofMillis(20))));
        a.complete("a");
        assertSame(a, get(bus.next()));
    }

    @Test
    void nextWithTimeoutCountsAsThePendingResult() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        CompletableFuture<Optional<CompletableFuture<?>>> pending = bus.next(Duration.ofSeconds(10));
        assertThrows(IllegalStateException.class, bus::next);
        assertThrows(IllegalStateException.class, () -> bus.next(Duration.ofSeconds(1)));

        // Cancelling gives up waiting, losing no events
        assertTrue(pending.cancel(false));
        a.complete("a");
        assertSame(a, get(bus.next()));
    }

    @Test
    void negativeOrNullTimeoutIsRejected() {
        assertThrows(NullPointerException.class, () -> bus.next(null));
        assertThrows(IllegalArgumentException.class, () -> bus.next(Duration.ofMillis(-1)));
        assertFalse(bus.next().isDone());
    }

    @Test
    void hugeTimeoutDoesNotOverflowOrWedgeBus() {
        CompletableFuture<Optional<CompletableFuture<?>>> pending =
            bus.next(Duration.ofSeconds(Long.MAX_VALUE));
        assertFalse(pending.isDone());
        assertTrue(pending.cancel(false));

        CompletableFuture<String> a = CompletableFuture.completedFuture("a");
        bus.register(a);
        assertSame(a, get(bus.next()));
    }

    @Test
    void whenCompleteOnCancelledNextWithTimeoutCanImmediatelyCallNext() {
        CompletableFuture<String> a = new CompletableFuture<>();
        bus.register(a);
        CompletableFuture<Optional<CompletableFuture<?>>> pending = bus.next(Duration.ofSeconds(10));
        AtomicReference<CompletableFuture<CompletableFuture<?>>> followUp = new AtomicReference<>();
        CompletableFuture<?> unused = pending.whenComplete((value, error) -> followUp.set(bus.next()));

        assertTrue(pending.cancel(false));
        assertNotNull(followUp.get());
        assertFalse(followUp.get().isDone());
        a.complete("a");
        assertSame(a, get(followUp.get()));
    }

    @Test
    void consumerCallbackOnNextWithTimeoutCanReEnterBus() throws Exception {
        CompletableFuture<String> a = new CompletableFuture<>();
        CompletableFuture<String> b = new CompletableFuture<>();
        bus.register(a);
        List<Optional<CompletableFuture<?>>> seen = new ArrayList<>();
        CompletableFuture<Void> chain = new CompletableFuture<>();

        CompletableFuture<?> unused = bus.next(Duration.ofSeconds(5)).thenAccept(first -> {
            seen.add(first);
            CompletableFuture<?> unused2 = bus.next(Duration.ofMillis(20)).thenAccept(second -> {
                seen.add(second);
                bus.register(b);
                CompletableFuture<?> unused3 = bus.next(Duration.ofSeconds(5)).thenAccept(third -> {
                    seen.add(third);
                    chain.complete(null);
                });
                b.complete("b");
            });
        });
        a.complete("a");
        chain.get(5, TimeUnit.SECONDS);
        assertEquals(List.of(Optional.of(a), Optional.empty(), Optional.of(b)), seen);
    }

    @Test
    void completingPendingNextExternallyReleasesSlotAndCancelsTimer() {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1);
        scheduler.setRemoveOnCancelPolicy(true);
        try {
            FlowEventBus scheduled = new FlowEventBus(scheduler);
            CompletableFuture<Optional<CompletableFuture<?>>> pending =
                scheduled.next(Duration.ofSeconds(60));
            assertEquals(1, scheduler.getQueue().size());

            assertTrue(pending.completeExceptionally(new TimeoutException("external timeout")));
            assertEquals(0, scheduler.getQueue().size());

            CompletableFuture<String> a = new CompletableFuture<>();
            scheduled.register(a);
            CompletableFuture<CompletableFuture<?>> next = scheduled.next();
            a.complete("a");
            assertSame(a, get(next));
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void completeNullWhileDeliveryInFlightRequeuesEventAndPreservesOrder() throws Exception {
        ExecutorService producers = Executors.newFixedThreadPool(2);
        try {
            // Timed next(Duration) completed externally with null while 'a' is in-flight and 'b' arrives concurrently
            SuspendedDelivery suspended1 = new SuspendedDelivery();
            FlowEventBus timedBus = new FlowEventBus(null, suspended1.hook);
            CompletableFuture<String> a = new CompletableFuture<>();
            CompletableFuture<String> b = new CompletableFuture<>();
            timedBus.register(a);
            timedBus.register(b);
            CompletableFuture<Optional<CompletableFuture<?>>> timedPending =
                timedBus.next(Duration.ofSeconds(10));

            Future<?> producerA = producers.submit(() -> a.complete("a"));
            suspended1.awaitEntered();
            Future<?> producerB = producers.submit(() -> b.complete("b"));
            producerB.get(5, TimeUnit.SECONDS);

            assertTrue(timedPending.complete(null));
            assertNull(get(timedPending));

            // Immediate follow-up before producerA resumes must reclaim 'a' ahead of 'b' without NPE.
            assertSame(a, get(timedBus.next()));
            suspended1.releaseAndAwait(producerA);

            assertEquals(Optional.of(b), get(timedBus.next(Duration.ZERO)));
            assertEquals(Optional.empty(), get(timedBus.next(Duration.ZERO)));

            // Plain next() completed externally with null under the same suspended in-flight interleaving
            SuspendedDelivery suspended2 = new SuspendedDelivery();
            FlowEventBus directBus = new FlowEventBus(null, suspended2.hook);
            CompletableFuture<String> c = new CompletableFuture<>();
            CompletableFuture<String> d = new CompletableFuture<>();
            directBus.register(c);
            directBus.register(d);
            CompletableFuture<CompletableFuture<?>> directPending = directBus.next();

            Future<?> producerC = producers.submit(() -> c.complete("c"));
            suspended2.awaitEntered();
            Future<?> producerD = producers.submit(() -> d.complete("d"));
            producerD.get(5, TimeUnit.SECONDS);

            assertTrue(directPending.complete(null));
            assertNull(get(directPending));

            assertEquals(Optional.of(c), get(directBus.next(Duration.ZERO)));
            suspended2.releaseAndAwait(producerC);

            assertSame(d, get(directBus.next()));
            assertEquals(Optional.empty(), get(directBus.next(Duration.ZERO)));
        } finally {
            producers.shutdownNow();
        }
    }

    @Test
    void controlledInFlightInterleavingsCoverBothTimeoutWinnersAndCancelWithIndependentProducers()
            throws Exception {
        ExecutorService producers = Executors.newFixedThreadPool(2);
        try {
            // 1. Timeout wins while 'a' is suspended in-flight and 'b' arrives on an independent producer
            ManualScheduler scheduler1 = new ManualScheduler();
            SuspendedDelivery suspended1 = new SuspendedDelivery();
            FlowEventBus timeoutWinsBus = new FlowEventBus(scheduler1, suspended1.hook);
            CompletableFuture<String> a1 = new CompletableFuture<>();
            CompletableFuture<String> b1 = new CompletableFuture<>();
            timeoutWinsBus.register(a1);
            timeoutWinsBus.register(b1);
            CompletableFuture<Optional<CompletableFuture<?>>> pending1 =
                timeoutWinsBus.next(Duration.ofSeconds(10));

            Future<?> prodA1 = producers.submit(() -> a1.complete("a1"));
            suspended1.awaitEntered();
            Future<?> prodB1 = producers.submit(() -> b1.complete("b1"));
            prodB1.get(5, TimeUnit.SECONDS);

            scheduler1.fireLastTimer();
            assertEquals(Optional.empty(), get(pending1));

            // Poll immediately while 'a1' is still suspended in dispatch()
            assertEquals(Optional.of(a1), get(timeoutWinsBus.next(Duration.ZERO)));
            suspended1.releaseAndAwait(prodA1);

            assertSame(b1, get(timeoutWinsBus.next()));
            assertEquals(Optional.empty(), get(timeoutWinsBus.next(Duration.ZERO)));

            // 2. Delivery wins while 'a' was suspended and 'b' arrived concurrently, racing late timeout callback
            ManualScheduler scheduler2 = new ManualScheduler();
            SuspendedDelivery suspended2 = new SuspendedDelivery();
            FlowEventBus deliveryWinsBus = new FlowEventBus(scheduler2, suspended2.hook);
            CompletableFuture<String> a2 = new CompletableFuture<>();
            CompletableFuture<String> b2 = new CompletableFuture<>();
            deliveryWinsBus.register(a2);
            deliveryWinsBus.register(b2);
            CompletableFuture<Optional<CompletableFuture<?>>> pending2 =
                deliveryWinsBus.next(Duration.ofSeconds(10));

            Future<?> prodA2 = producers.submit(() -> a2.complete("a2"));
            suspended2.awaitEntered();
            Future<?> prodB2 = producers.submit(() -> b2.complete("b2"));
            prodB2.get(5, TimeUnit.SECONDS);

            suspended2.releaseAndAwait(prodA2);
            assertEquals(Optional.of(a2), get(pending2));
            assertTrue(scheduler2.lastTimerCancelled());

            // Even if the timer runnable had already begun running concurrently, it loses the CAS harmlessly
            scheduler2.fireLastTimerEvenIfCancelled();
            assertEquals(Optional.of(a2), get(pending2));
            assertEquals(Optional.of(b2), get(deliveryWinsBus.next(Duration.ZERO)));
            assertEquals(Optional.empty(), get(deliveryWinsBus.next(Duration.ZERO)));

            // 3. Cancellation wins while 'a' is suspended in-flight and 'b' arrives on an independent producer
            SuspendedDelivery suspended3 = new SuspendedDelivery();
            FlowEventBus cancelWinsBus = new FlowEventBus(null, suspended3.hook);
            CompletableFuture<String> a3 = new CompletableFuture<>();
            CompletableFuture<String> b3 = new CompletableFuture<>();
            cancelWinsBus.register(a3);
            cancelWinsBus.register(b3);
            CompletableFuture<Optional<CompletableFuture<?>>> pending3 =
                cancelWinsBus.next(Duration.ofSeconds(10));

            Future<?> prodA3 = producers.submit(() -> a3.complete("a3"));
            suspended3.awaitEntered();
            Future<?> prodB3 = producers.submit(() -> b3.complete("b3"));
            prodB3.get(5, TimeUnit.SECONDS);

            assertTrue(pending3.cancel(false));
            // Immediate next() before prodA3 resumes must still deliver a3 before b3
            assertSame(a3, get(cancelWinsBus.next()));
            assertEquals(Optional.of(b3), get(cancelWinsBus.next(Duration.ZERO)));

            suspended3.releaseAndAwait(prodA3);
            assertEquals(Optional.empty(), get(cancelWinsBus.next(Duration.ZERO)));
        } finally {
            producers.shutdownNow();
        }
    }

    @Test
    void timeoutRunsOnTheGivenSchedulerAndIsCancelledByADelivery() throws Exception {
        ScheduledThreadPoolExecutor scheduler =
            new ScheduledThreadPoolExecutor(1, runnable -> new Thread(runnable, "bus-timer"));
        scheduler.setRemoveOnCancelPolicy(true);
        try {
            FlowEventBus scheduled = new FlowEventBus(scheduler);

            CompletableFuture<Optional<CompletableFuture<?>>> timingOut = scheduled.next(Duration.ofMillis(200));
            AtomicReference<String> thread = new AtomicReference<>();
            CompletableFuture<Void> callback = timingOut.thenRun(() -> thread.set(Thread.currentThread().getName()));
            callback.get(5, TimeUnit.SECONDS);
            assertEquals(Optional.empty(), get(timingOut));
            assertEquals("bus-timer", thread.get());

            CompletableFuture<String> a = new CompletableFuture<>();
            scheduled.register(a);
            CompletableFuture<Optional<CompletableFuture<?>>> delivered = scheduled.next(Duration.ofSeconds(10));
            assertEquals(1, scheduler.getQueue().size());
            a.complete("a");
            assertEquals(Optional.of(a), get(delivered));
            assertEquals(0, scheduler.getQueue().size());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void rejectedTimerFailsTheResultAndLeavesNoPendingResult() {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1);
        scheduler.shutdown();
        FlowEventBus scheduled = new FlowEventBus(scheduler);

        // Zero timeout and already-fired futures need no timer, so a shut-down scheduler doesn't affect them.
        assertEquals(Optional.empty(), get(scheduled.next(Duration.ZERO)));
        CompletableFuture<String> ready = CompletableFuture.completedFuture("ready");
        scheduled.register(ready);
        assertEquals(Optional.of(ready), get(scheduled.next(Duration.ofSeconds(1))));

        CompletableFuture<Optional<CompletableFuture<?>>> next = scheduled.next(Duration.ofSeconds(1));
        ExecutionException e = assertThrows(ExecutionException.class, () -> next.get(5, TimeUnit.SECONDS));
        assertTrue(e.getCause() instanceof RejectedExecutionException);
        assertFalse(scheduled.next().isDone());
    }

    @Test
    void cancellingNextWithTimeoutWhileAFutureIsDeliveredLosesNoEvents() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            for (int i = 0; i < 5000; i++) {
                FlowEventBus raced = new FlowEventBus();
                CompletableFuture<String> a = new CompletableFuture<>();
                raced.register(a);
                CompletableFuture<Optional<CompletableFuture<?>>> next = raced.next(Duration.ofSeconds(10));

                Future<?> firing = worker.submit(() -> {
                    await(start);
                    a.complete("a");
                });
                await(start);
                next.cancel(false);
                firing.get(5, TimeUnit.SECONDS);

                // a is delivered exactly once: to the cancelled call if its cancel lost, otherwise to the next call
                if (next.isCancelled()) {
                    assertEquals(Optional.of(a), get(raced.next(Duration.ZERO)), "iteration " + i);
                } else {
                    assertEquals(Optional.of(a), get(next), "iteration " + i);
                    assertEquals(Optional.empty(), get(raced.next(Duration.ZERO)), "iteration " + i);
                }
            }
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void cancellingWhileMultipleFuturesFirePreservesFiringOrder() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            for (int i = 0; i < 3000; i++) {
                FlowEventBus raced = new FlowEventBus();
                CompletableFuture<String> a = new CompletableFuture<>();
                CompletableFuture<String> b = new CompletableFuture<>();
                raced.register(a);
                raced.register(b);
                CompletableFuture<Optional<CompletableFuture<?>>> pending = raced.next(Duration.ofSeconds(10));

                Future<?> firing = worker.submit(() -> {
                    await(start);
                    a.complete("a");
                    b.complete("b");
                });
                await(start);
                pending.cancel(false);

                List<CompletableFuture<?>> delivered = new ArrayList<>(2);
                if (!pending.isCancelled()) {
                    delivered.add(get(pending).orElseThrow());
                }
                while (delivered.size() < 2) {
                    delivered.add(get(raced.next()));
                }
                firing.get(5, TimeUnit.SECONDS);

                assertEquals(List.of(a, b), delivered, "iteration " + i);
                assertEquals(Optional.empty(), get(raced.next(Duration.ZERO)), "iteration " + i);
            }
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void timeoutRacingWithDeliveryDeliversExactlyOnce() throws Exception {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1);
        scheduler.setRemoveOnCancelPolicy(true);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            for (int i = 0; i < 2000; i++) {
                FlowEventBus raced = new FlowEventBus(scheduler);
                CompletableFuture<String> a = new CompletableFuture<>();
                raced.register(a);
                CompletableFuture<Optional<CompletableFuture<?>>> pending =
                    raced.next(Duration.ofNanos(1_000));

                Future<?> firing = worker.submit(() -> {
                    await(start);
                    a.complete("a");
                });
                await(start);
                Optional<CompletableFuture<?>> timed = get(pending);
                firing.get(5, TimeUnit.SECONDS);

                if (timed.isPresent()) {
                    assertSame(a, timed.get(), "iteration " + i);
                    assertEquals(Optional.empty(), get(raced.next(Duration.ZERO)), "iteration " + i);
                } else {
                    assertEquals(Optional.of(a), get(raced.next(Duration.ZERO)), "iteration " + i);
                    assertEquals(Optional.empty(), get(raced.next(Duration.ZERO)), "iteration " + i);
                }
            }
        } finally {
            worker.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    static <T> T get(CompletableFuture<T> future) {
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final class SuspendedDelivery {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean first = new AtomicBoolean(true);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final AtomicBoolean resumed = new AtomicBoolean();
        final Runnable hook = () -> {
            if (first.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        AssertionError timedOut =
                            new AssertionError("Timed out waiting to resume suspended delivery");
                        failure.set(timedOut);
                        throw timedOut;
                    }
                    resumed.set(true);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    AssertionError interrupted = new AssertionError(e);
                    failure.set(interrupted);
                    throw interrupted;
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                    throw t;
                }
            }
        };

        void awaitEntered() throws InterruptedException {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertNull(failure.get());
        }

        void releaseAndAwait(Future<?> producer) throws Exception {
            release.countDown();
            producer.get(5, TimeUnit.SECONDS);
            Throwable error = failure.get();
            if (error != null) {
                throw new AssertionError("Suspended delivery failed", error);
            }
            assertTrue(resumed.get());
        }
    }

    static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final class ManualScheduler extends AbstractExecutorService
            implements ScheduledExecutorService {
        private volatile ManualTimer lastTimer;

        void fireLastTimer() {
            ManualTimer timer = lastTimer;
            assertNotNull(timer);
            if (!timer.cancelled.get()) {
                timer.command.run();
            }
        }

        void fireLastTimerEvenIfCancelled() {
            ManualTimer timer = lastTimer;
            assertNotNull(timer);
            timer.command.run();
        }

        boolean lastTimerCancelled() {
            ManualTimer timer = lastTimer;
            assertNotNull(timer);
            return timer.cancelled.get();
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            ManualTimer timer = new ManualTimer(command);
            lastTimer = timer;
            return timer;
        }

        @Override
        public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(
                Runnable command, long initialDelay, long period, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(
                Runnable command, long initialDelay, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void shutdown() {}

        @Override
        public List<Runnable> shutdownNow() {
            return Collections.emptyList();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks) {
            throw new UnsupportedOperationException();
        }

        private static final class ManualTimer implements ScheduledFuture<Object> {
            private final Runnable command;
            private final AtomicBoolean cancelled = new AtomicBoolean();

            ManualTimer(Runnable command) {
                this.command = command;
            }

            @Override
            public long getDelay(TimeUnit unit) {
                return 0;
            }

            @Override
            public int compareTo(Delayed other) {
                return 0;
            }

            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                return cancelled.compareAndSet(false, true);
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }

            @Override
            public boolean isDone() {
                return cancelled.get();
            }

            @Override
            public Object get() {
                throw new UnsupportedOperationException();
            }

            @Override
            public Object get(long timeout, TimeUnit unit) {
                throw new UnsupportedOperationException();
            }
        }
    }
}
