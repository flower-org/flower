package com.flower.resume;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.EventCall;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.flow.State;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepCall;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.functions.TransitFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.Resumed;
import com.flower.anno.params.transit.InRetOrException;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowResume;
import com.flower.conf.ResumedPrm;
import com.flower.conf.ReturnValueOrException;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/** The @Resumed flag: set on resume, shared by the Flow's functions, cleared by reset() / restore(). */
public class ResumedFlagTest {
  static final List<String> RESTORED_TAIL =
      List.of("global restore true", "restored", "transit restore false", "work false restored");

  /** Runs {@code test} with an initialized Flower, then shuts its scheduler down. */
  static void withFlower(Consumer<Flower> test) {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(RF_Globals.class);
      flower.registerFlow(RF_Flow.class);
      flower.initialize();
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  static List<String> resume(Flower flower, FlowResume.Builder<RF_Flow> resume) {
    try {
      return flower.getFlowResumer(RF_Flow.class).resume(resume.build()).getFuture().get(10, TimeUnit.SECONDS).log;
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  static List<String> concat(List<String> head, List<String> tail) {
    List<String> all = new ArrayList<>(head);
    all.addAll(tail);
    return all;
  }

  @Test
  void notSetForANormalRun() {
    withFlower(
        flower -> {
          RF_Flow state;
          try {
            state = flower.getFlowExec(RF_Flow.class).runFlow(new RF_Flow()).getFuture().get(10, TimeUnit.SECONDS);
          } catch (Exception e) {
            throw new AssertionError(e);
          }
          assertEquals(
              List.of(
                  "step prepare false",
                  "transit-on-exception prepare false",
                  "global restore false",
                  "transit restore false",
                  "work false fresh"),
              state.log);
        });
  }

  @Test
  void setForAllFunctionKindsUntilRestored() {
    List<String> fromStart =
        concat(List.of("step prepare true", "transit-on-exception prepare true"), RESTORED_TAIL);
    withFlower(
        flower -> {
          assertEquals(fromStart, resume(flower, FlowResume.after(EventType.BEFORE_FLOW, new RF_Flow())));
          assertEquals(
              fromStart, resume(flower, FlowResume.after(EventType.BEFORE_STEP, new RF_Flow()).step("prepare")));
          assertEquals(
              concat(List.of("transit-on-exception prepare true"), RESTORED_TAIL),
              resume(
                  flower,
                  FlowResume.after(EventType.AFTER_EXEC, new RF_Flow())
                      .step("prepare")
                      .stepException(new IllegalStateException("boom"))));
        });
  }

  @Test
  void setWhenResumedAfterAStep() {
    withFlower(
        flower -> {
          assertEquals(
              RESTORED_TAIL,
              resume(
                  flower,
                  FlowResume.after(EventType.AFTER_STEP_ITERATION, new RF_Flow()).step("prepare").nextStep("restore")));
          assertEquals(
              RESTORED_TAIL,
              resume(flower, FlowResume.after(EventType.AFTER_STEP, new RF_Flow()).step("prepare").nextStep("restore")));
        });
  }

  @Test
  void staysSetUntilCleared() {
    withFlower(
        flower ->
            assertEquals(
                List.of("work true null"),
                resume(flower, FlowResume.after(EventType.AFTER_STEP, new RF_Flow()).step("restore").nextStep("work"))));
  }

  @Test
  void rejectedInEventFunction() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(RF_EventFlow.class);
      flower.registerEventProfile(RF_EventProfile.class);
      Throwable e = assertThrows(Throwable.class, flower::initialize);
      assertTrue(e.getMessage().contains("annotated as @Resumed can only be used in StepFunction"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void rejectedInGlobalFunctionCalledFromEvent() {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(RF_EventGlobals.class);
      flower.registerFlow(RF_EventCallFlow.class);
      flower.registerEventProfile(RF_EventCallProfile.class);
      Throwable e = assertThrows(Throwable.class, flower::initialize);
      assertTrue(e.getMessage().contains("annotated as @Resumed can only be used in StepFunction"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void wrongTypeRejected() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(RF_WrongTypeFlow.class);
      Throwable e = assertThrows(Throwable.class, flower::initialize);
      assertTrue(e.getMessage().contains("ResumedPrm"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  // ---------------- ResumedPrm ----------------

  static Supplier<CompletableFuture<?>> mustNotRun() {
    return () -> {
      throw new AssertionError("must not run");
    };
  }

  static Supplier<CompletableFuture<?>> counting(AtomicInteger runs) {
    return () -> {
      runs.incrementAndGet();
      return CompletableFuture.completedFuture(null);
    };
  }

  /** The exception a failed future fails with. */
  static Throwable failure(CompletableFuture<?> future) {
    assertTrue(future.isCompletedExceptionally(), String.valueOf(future));
    return assertThrows(ExecutionException.class, future::get).getCause();
  }

  @Test
  void notResumedIsANoOp() throws Exception {
    ResumedPrm flag = ResumedPrm.of(false);
    assertSame(flag, ResumedPrm.of(false));
    assertFalse(flag.isResumed());
    flag.reset();
    assertFalse(flag.restore(mustNotRun()).get());
    assertFalse(flag.isResumed());
  }

  @Test
  void nullRestorerRejectedEvenIfNotResumed() {
    assertThrows(NullPointerException.class, () -> ResumedPrm.of(false).restore(null));
    ResumedPrm flag = ResumedPrm.of(true);
    flag.reset();
    assertThrows(NullPointerException.class, () -> flag.restore(null));
  }

  @Test
  void reentrantCallsFromRestorerRejected() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    CompletableFuture<Boolean> resetInside =
        flag.restore(
            () -> {
              flag.reset();
              return CompletableFuture.completedFuture(null);
            });
    assertTrue(failure(resetInside) instanceof IllegalStateException);
    assertTrue(flag.isResumed(), "a rejected reentrant reset() must not clear the flag");

    CompletableFuture<Boolean> restoreInside =
        flag.restore(
            () -> {
              flag.restore(mustNotRun());
              return CompletableFuture.completedFuture(null);
            });
    assertTrue(failure(restoreInside) instanceof IllegalStateException);
    assertTrue(flag.isResumed(), "a rejected reentrant restore() must not clear the flag");

    // The guard is released: a proper restore still works
    assertTrue(flag.restore(() -> CompletableFuture.completedFuture(null)).get());
    assertFalse(flag.isResumed());
  }

  @Test
  void resetClears() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    assertTrue(flag.isResumed());
    flag.reset();
    assertFalse(flag.isResumed());
    assertFalse(flag.restore(mustNotRun()).get());
  }

  @Test
  void restoreRunsOnce() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    AtomicInteger runs = new AtomicInteger();
    assertTrue(flag.restore(counting(runs)).get());
    assertFalse(flag.restore(counting(runs)).get());
    assertEquals(1, runs.get());
    assertFalse(flag.isResumed());
  }

  @Test
  void failedRestoreKeepsTheFlagForARetry() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    IllegalStateException thrown = new IllegalStateException("can't connect");
    assertSame(thrown, failure(flag.restore(() -> { throw thrown; })));
    assertTrue(flag.isResumed());

    IllegalStateException failedAsync = new IllegalStateException("connection refused");
    assertSame(failedAsync, failure(flag.restore(() -> CompletableFuture.failedFuture(failedAsync))));
    assertTrue(flag.isResumed());

    assertTrue(failure(flag.restore(() -> null)) instanceof NullPointerException);
    assertTrue(flag.isResumed());

    AtomicInteger runs = new AtomicInteger();
    assertTrue(flag.restore(counting(runs)).get());
    assertEquals(1, runs.get());
    assertFalse(flag.isResumed());
  }

  @Test
  void callsDuringARunningRestoreShareItWithoutBlocking() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    CompletableFuture<Void> connecting = new CompletableFuture<>();
    CompletableFuture<Boolean> first = flag.restore(() -> connecting);
    // Returns at once, without waiting for the running restore, and doesn't start another one
    CompletableFuture<Boolean> second = flag.restore(mustNotRun());
    assertFalse(first.isDone());
    assertFalse(second.isDone());
    assertTrue(flag.isResumed(), "cleared only once restored");

    connecting.complete(null);
    assertTrue(first.get(10, TimeUnit.SECONDS));
    assertFalse(second.get(10, TimeUnit.SECONDS));
    assertFalse(flag.isResumed());
  }

  @Test
  void aFailedRunningRestoreFailsItsSharersAndCanBeRetried() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    CompletableFuture<Void> connecting = new CompletableFuture<>();
    CompletableFuture<Boolean> first = flag.restore(() -> connecting);
    CompletableFuture<Boolean> second = flag.restore(mustNotRun());

    IllegalStateException refused = new IllegalStateException("connection refused");
    connecting.completeExceptionally(refused);
    assertSame(refused, failure(first));
    assertSame(refused, failure(second));
    assertTrue(flag.isResumed());

    AtomicInteger runs = new AtomicInteger();
    assertTrue(flag.restore(counting(runs)).get());
    assertEquals(1, runs.get());
  }

  @Test
  void callsFromAnotherThreadDuringTheRestorerCallAreNotRejected() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    CountDownLatch inRestorer = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<CompletableFuture<Boolean>> first =
        CompletableFuture.supplyAsync(
            () ->
                flag.restore(
                    () -> {
                      inRestorer.countDown();
                      await(release);
                      return CompletableFuture.completedFuture(null);
                    }));
    assertTrue(inRestorer.await(10, TimeUnit.SECONDS));
    // Another thread, while the restorer is being called: shares the running restore, without waiting
    CompletableFuture<Boolean> second = flag.restore(mustNotRun());
    assertFalse(second.isDone());

    release.countDown();
    assertTrue(first.get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS));
    assertFalse(second.get(10, TimeUnit.SECONDS));
  }

  static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(10, TimeUnit.SECONDS));
    } catch (InterruptedException e) {
      throw new AssertionError(e);
    }
  }
}

/** Runtime state that isn't persisted, kept in one holder created with the Flow state. */
class RF_Runtime {
  @Nullable volatile String connection;
}

@GlobalFunctionContainer
class RF_Globals {
  @GlobalFunction
  static CompletableFuture<Void> restoreRuntime(
      @In List<String> log, @In RF_Runtime runtime, @Resumed ResumedPrm resumed) {
    log.add("global restore " + resumed.isResumed());
    // Restores asynchronously: the Flow continues once it's done
    return resumed
        .restore(
            () ->
                CompletableFuture.runAsync(
                    () -> {
                      runtime.connection = "restored";
                      log.add("restored");
                    },
                    CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS)))
        .thenApply(ran -> null);
  }
}

@FlowType(firstStep = "prepare")
class RF_Flow {
  @State final List<String> log = Collections.synchronizedList(new ArrayList<>());
  @State final RF_Runtime runtime = new RF_Runtime();

  @StepFunction(transit = "afterPrepare")
  static void prepare(@In List<String> log, @In RF_Runtime runtime, @Resumed ResumedPrm resumed) {
    log.add("step prepare " + resumed.isResumed());
    runtime.connection = "fresh";
    throw new IllegalStateException("boom");
  }

  @TransitFunction
  static Transition afterPrepare(
      @InRetOrException ReturnValueOrException<Void> ret,
      @In List<String> log,
      @Resumed ResumedPrm resumed,
      @StepRef Transition restore) {
    log.add("transit-on-exception prepare " + resumed.isResumed());
    return restore;
  }

  @StepCall(globalFunctionContainer = RF_Globals.class, globalFunctionName = "restoreRuntime", transit = "afterRestore")
  static void restore(@In List<String> log, @In RF_Runtime runtime, @Resumed ResumedPrm resumed) {}

  @TransitFunction
  static Transition afterRestore(@In List<String> log, @Resumed ResumedPrm resumed, @StepRef Transition work) {
    log.add("transit restore " + resumed.isResumed());
    return work;
  }

  @SimpleStepFunction
  static Transition work(
      @In List<String> log, @In RF_Runtime runtime, @Resumed ResumedPrm resumed, @Terminal Transition end) {
    log.add("work " + resumed.isResumed() + " " + runtime.connection);
    return end;
  }
}

@FlowType(firstStep = "step")
@EventProfiles({RF_EventProfile.class})
class RF_EventFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "RF_EventProfile")
class RF_EventProfile {
  public RF_EventProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW)
  static void event(@Resumed ResumedPrm resumed) {}
}

@GlobalFunctionContainer
class RF_EventGlobals {
  @GlobalFunction
  static void event(@Resumed ResumedPrm resumed) {}
}

@FlowType(firstStep = "step")
@EventProfiles({RF_EventCallProfile.class})
class RF_EventCallFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "RF_EventCallProfile")
class RF_EventCallProfile {
  public RF_EventCallProfile() {}

  @EventCall(globalFunctionContainer = RF_EventGlobals.class, globalFunctionName = "event", types = EventType.BEFORE_FLOW)
  static void event(@Resumed ResumedPrm resumed) {}
}

@FlowType(firstStep = "only")
class RF_WrongTypeFlow {
  @SimpleStepFunction
  static Transition only(@Resumed boolean resumed, @Terminal Transition end) {
    return end;
  }
}
