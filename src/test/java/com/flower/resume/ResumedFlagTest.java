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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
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

  @Test
  void notResumedIsANoOp() {
    ResumedPrm flag = ResumedPrm.of(false);
    assertSame(flag, ResumedPrm.of(false));
    assertFalse(flag.isResumed());
    flag.reset();
    assertFalse(flag.restore(() -> { throw new AssertionError("must not run"); }));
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
  void reentrantCallsFromRestorerRejected() {
    ResumedPrm flag = ResumedPrm.of(true);
    assertThrows(IllegalStateException.class, () -> flag.restore(flag::reset));
    assertTrue(flag.isResumed(), "a rejected reentrant reset() must not clear the flag");
    assertThrows(IllegalStateException.class, () -> flag.restore(() -> flag.restore(() -> {})));
    assertTrue(flag.isResumed(), "a rejected reentrant restore() must not clear the flag");

    // The guard is released: a proper restore still works
    assertTrue(flag.restore(() -> {}));
    assertFalse(flag.isResumed());
  }

  @Test
  void resetClears() {
    ResumedPrm flag = ResumedPrm.of(true);
    assertTrue(flag.isResumed());
    flag.reset();
    assertFalse(flag.isResumed());
    assertFalse(flag.restore(() -> { throw new AssertionError("must not run"); }));
  }

  @Test
  void restoreRunsOnce() {
    ResumedPrm flag = ResumedPrm.of(true);
    AtomicInteger runs = new AtomicInteger();
    assertTrue(flag.restore(runs::incrementAndGet));
    assertFalse(flag.restore(runs::incrementAndGet));
    assertEquals(1, runs.get());
    assertFalse(flag.isResumed());
  }

  @Test
  void failedRestoreKeepsTheFlagForARetry() {
    ResumedPrm flag = ResumedPrm.of(true);
    IllegalStateException failure = new IllegalStateException("can't connect");
    assertSame(failure, assertThrows(IllegalStateException.class, () -> flag.restore(() -> { throw failure; })));
    assertTrue(flag.isResumed());

    AtomicInteger runs = new AtomicInteger();
    assertTrue(flag.restore(runs::incrementAndGet));
    assertEquals(1, runs.get());
    assertFalse(flag.isResumed());
  }

  @Test
  void concurrentRestoreWaitsForTheRunningOne() throws Exception {
    ResumedPrm flag = ResumedPrm.of(true);
    CountDownLatch restoring = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    List<String> runtime = Collections.synchronizedList(new ArrayList<>());

    CompletableFuture<Boolean> first =
        CompletableFuture.supplyAsync(
            () ->
                flag.restore(
                    () -> {
                      restoring.countDown();
                      await(finish);
                      runtime.add("restored");
                    }));
    assertTrue(restoring.await(10, TimeUnit.SECONDS));

    CompletableFuture<List<String>> second =
        CompletableFuture.supplyAsync(
            () -> {
              boolean ran = flag.restore(() -> runtime.add("restored twice"));
              List<String> seen = new ArrayList<>(runtime);
              seen.add("second ran: " + ran);
              return seen;
            });
    Thread.sleep(100);
    assertFalse(second.isDone(), "a concurrent restore must wait for the running one");

    finish.countDown();
    assertTrue(first.get(10, TimeUnit.SECONDS));
    assertEquals(List.of("restored", "second ran: false"), second.get(10, TimeUnit.SECONDS));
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
  static void restoreRuntime(@In List<String> log, @In RF_Runtime runtime, @Resumed ResumedPrm resumed) {
    log.add("global restore " + resumed.isResumed());
    resumed.restore(
        () -> {
          runtime.connection = "restored";
          log.add("restored");
        });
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
