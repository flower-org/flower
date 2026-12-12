package com.flower.resume;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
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
import com.flower.anno.params.common.RuntimeStateSetup;
import com.flower.anno.params.transit.InRetOrException;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowResume;
import com.flower.conf.ReturnValueOrException;
import com.flower.conf.RuntimeStateSetupPrm;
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

/**
 * @RuntimeStateSetup: every execution, fresh or resumed, starts with nothing set up; setup is shared by the Flow's
 * functions, once per key, and retried after a failure.
 */
public class RuntimeStateSetupTest {
  /** What the Flow logs from the setup on: the global function sets up, the rest see it done. */
  static List<String> setUpTail(boolean resumed) {
    return List.of("global ensure false", "set up", "transit ensure true", "work true " + resumed + " set up");
  }

  /** Runs {@code test} with an initialized Flower, then shuts its scheduler down. */
  static void withFlower(Consumer<Flower> test) {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(RS_Globals.class);
      flower.registerFlow(RS_Flow.class, RS_KeyedFlow.class);
      flower.initialize();
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  static <T> T run(Flower flower, Class<T> flowType, T flow) {
    try {
      return flower.getFlowExec(flowType).runFlow(flow).getFuture().get(10, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  static List<String> resume(Flower flower, FlowResume.Builder<RS_Flow> resume) {
    try {
      return flower.getFlowResumer(RS_Flow.class).resume(resume.build()).getFuture().get(10, TimeUnit.SECONDS).log;
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  static List<String> concat(List<String> head, List<String> tail) {
    List<String> all = new ArrayList<>(head);
    all.addAll(tail);
    return all;
  }

  // ---------------- In Flows ----------------

  @Test
  void freshRunSetsUpLikeAResume() {
    withFlower(
        flower ->
            assertEquals(
                concat(List.of("step prepare false false", "transit-on-exception prepare false"), setUpTail(false)),
                run(flower, RS_Flow.class, new RS_Flow()).log));
  }

  @Test
  void resumeSetsUpForAllFunctionKinds() {
    List<String> fromStart =
        concat(List.of("step prepare false true", "transit-on-exception prepare false"), setUpTail(true));
    withFlower(
        flower -> {
          assertEquals(fromStart, resume(flower, FlowResume.after(EventType.BEFORE_FLOW, new RS_Flow())));
          assertEquals(
              fromStart, resume(flower, FlowResume.after(EventType.BEFORE_STEP, new RS_Flow()).step("prepare")));
          assertEquals(
              concat(List.of("transit-on-exception prepare false"), setUpTail(true)),
              resume(
                  flower,
                  FlowResume.after(EventType.AFTER_EXEC, new RS_Flow())
                      .step("prepare")
                      .stepException(new IllegalStateException("boom"))));
        });
  }

  @Test
  void resumeAfterAStepSetsUp() {
    withFlower(
        flower -> {
          assertEquals(
              setUpTail(true),
              resume(
                  flower,
                  FlowResume.after(EventType.AFTER_STEP_ITERATION, new RS_Flow()).step("prepare").nextStep("setUp")));
          assertEquals(
              setUpTail(true),
              resume(flower, FlowResume.after(EventType.AFTER_STEP, new RS_Flow()).step("prepare").nextStep("setUp")));
        });
  }

  @Test
  void notDoneUntilEnsured() {
    withFlower(
        flower ->
            assertEquals(
                List.of("work false true null"),
                resume(flower, FlowResume.after(EventType.AFTER_STEP, new RS_Flow()).step("setUp").nextStep("work"))));
  }

  @Test
  void eachExecutionStartsWithNothingSetUp() {
    withFlower(
        flower -> {
          RS_KeyedFlow.connects.set(0);
          RS_KeyedFlow.subscribes.set(0);
          run(flower, RS_KeyedFlow.class, new RS_KeyedFlow());
          run(flower, RS_KeyedFlow.class, new RS_KeyedFlow());
          // Each execution connects once, though two of its Steps need the connection
          assertEquals(2, RS_KeyedFlow.connects.get());
          assertEquals(2, RS_KeyedFlow.subscribes.get());
        });
  }

  @Test
  void keysAreSetUpOnlyWhereNeeded() {
    withFlower(
        flower -> {
          RS_KeyedFlow.connects.set(0);
          RS_KeyedFlow.subscribes.set(0);
          // Resumed at the last Step, which only needs the connection
          RS_KeyedFlow flow =
              flower
                  .getFlowResumer(RS_KeyedFlow.class)
                  .resume(
                      FlowResume.after(EventType.AFTER_STEP, new RS_KeyedFlow())
                          .step("subscribe")
                          .nextStep("publish")
                          .build())
                  .getFuture()
                  .join();
          assertEquals(List.of("publish connected"), flow.log);
          assertEquals(1, RS_KeyedFlow.connects.get());
          assertEquals(0, RS_KeyedFlow.subscribes.get());
        });
  }

  @Test
  void rejectedInEventFunction() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(RS_EventFlow.class);
      flower.registerEventProfile(RS_EventProfile.class);
      Throwable e = assertThrows(Throwable.class, flower::initialize);
      assertTrue(
          e.getMessage().contains("annotated as @RuntimeStateSetup can only be used in StepFunction"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void rejectedInGlobalFunctionCalledFromEvent() {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(RS_EventGlobals.class);
      flower.registerFlow(RS_EventCallFlow.class);
      flower.registerEventProfile(RS_EventCallProfile.class);
      Throwable e = assertThrows(Throwable.class, flower::initialize);
      assertTrue(
          e.getMessage().contains("annotated as @RuntimeStateSetup can only be used in StepFunction"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void wrongTypeRejected() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(RS_WrongTypeFlow.class);
      Throwable e = assertThrows(Throwable.class, flower::initialize);
      assertTrue(e.getMessage().contains("RuntimeStateSetupPrm"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  // ---------------- RuntimeStateSetupPrm ----------------

  enum Key {
    CONNECTION,
    SUBSCRIPTION
  }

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
  void newInstancesHaveNothingSetUp() {
    RuntimeStateSetupPrm fresh = RuntimeStateSetupPrm.of(false);
    RuntimeStateSetupPrm resumed = RuntimeStateSetupPrm.of(true);
    assertNotSame(fresh, RuntimeStateSetupPrm.of(false));
    assertFalse(fresh.wasResumed());
    assertTrue(resumed.wasResumed());
    for (RuntimeStateSetupPrm setup : List.of(fresh, resumed)) {
      assertFalse(setup.isDone());
      assertFalse(setup.isDone(Key.CONNECTION));
    }
  }

  @Test
  void nullKeyOrSetupRejectedEvenIfDone() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    assertThrows(NullPointerException.class, () -> setup.ensure(null));
    assertThrows(NullPointerException.class, () -> setup.ensure(null, mustNotRun()));
    assertTrue(setup.ensure(() -> CompletableFuture.completedFuture(null)).get());
    assertTrue(setup.ensure(Key.CONNECTION, () -> CompletableFuture.completedFuture(null)).get());
    assertThrows(NullPointerException.class, () -> setup.ensure(null));
    assertThrows(NullPointerException.class, () -> setup.ensure(Key.CONNECTION, null));
    assertThrows(NullPointerException.class, () -> setup.isDone(null));
  }

  @Test
  void ensureRunsOncePerKey() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    AtomicInteger runs = new AtomicInteger();
    assertTrue(setup.ensure(Key.CONNECTION, counting(runs)).get());
    assertFalse(setup.ensure(Key.CONNECTION, counting(runs)).get());
    assertEquals(1, runs.get());
    assertTrue(setup.isDone(Key.CONNECTION));
  }

  @Test
  void keysAreIndependent() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    assertTrue(setup.ensure(Key.CONNECTION, () -> CompletableFuture.completedFuture(null)).get());
    assertFalse(setup.isDone(Key.SUBSCRIPTION));
    // The default key is just one more key: it doesn't cover the named ones, nor they it
    assertFalse(setup.isDone());
    assertTrue(setup.ensure(() -> CompletableFuture.completedFuture(null)).get());
    assertFalse(setup.isDone(Key.SUBSCRIPTION));

    // A failing key doesn't affect another
    IllegalStateException refused = new IllegalStateException("refused");
    assertSame(refused, failure(setup.ensure(Key.SUBSCRIPTION, () -> CompletableFuture.failedFuture(refused))));
    assertTrue(setup.isDone(Key.CONNECTION));
    assertFalse(setup.isDone(Key.SUBSCRIPTION));
  }

  @Test
  void keysAreComparedWithEquals() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    assertTrue(setup.ensure(new String("connection"), () -> CompletableFuture.completedFuture(null)).get());
    assertTrue(setup.isDone(new String("connection")));
    assertFalse(setup.ensure(new String("connection"), mustNotRun()).get());
  }

  @Test
  void dependentKeysCompose() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    List<String> order = Collections.synchronizedList(new ArrayList<>());
    Supplier<CompletableFuture<Boolean>> subscribe =
        () ->
            setup
                .ensure(Key.CONNECTION, () -> CompletableFuture.runAsync(() -> order.add("connect")))
                .thenCompose(
                    ran ->
                        setup.ensure(Key.SUBSCRIPTION, () -> CompletableFuture.runAsync(() -> order.add("subscribe"))));
    assertTrue(subscribe.get().get(10, TimeUnit.SECONDS));
    assertFalse(subscribe.get().get(10, TimeUnit.SECONDS));
    assertEquals(List.of("connect", "subscribe"), order);
  }

  @Test
  void setupMayEnsureAnotherKey() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    AtomicInteger connects = new AtomicInteger();
    assertTrue(
        setup
            .ensure(Key.SUBSCRIPTION, () -> setup.ensure(Key.CONNECTION, counting(connects)))
            .get(10, TimeUnit.SECONDS));
    assertTrue(setup.isDone(Key.CONNECTION));
    assertTrue(setup.isDone(Key.SUBSCRIPTION));
    assertEquals(1, connects.get());
  }

  @Test
  void reentrantEnsureForItsOwnKeyRejected() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(true);
    CompletableFuture<Boolean> ensureInside =
        setup.ensure(
            Key.CONNECTION,
            () -> {
              setup.ensure(Key.CONNECTION, mustNotRun());
              return CompletableFuture.completedFuture(null);
            });
    assertTrue(failure(ensureInside) instanceof IllegalStateException);
    assertFalse(setup.isDone(Key.CONNECTION), "a rejected reentrant ensure() must not mark it done");

    // The guard is released: a proper setup still works
    assertTrue(setup.ensure(Key.CONNECTION, () -> CompletableFuture.completedFuture(null)).get());
    assertTrue(setup.isDone(Key.CONNECTION));
  }

  @Test
  void synchronousSetupThroughEnsure() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    List<String> client = new ArrayList<>();
    assertTrue(
        setup.ensure(
                Key.CONNECTION,
                () -> {
                  client.add("created");
                  return CompletableFuture.completedFuture(null);
                })
            .get());
    assertTrue(setup.isDone(Key.CONNECTION));
    assertEquals(List.of("created"), client);
  }

  @Test
  void completedResultsAreNotShared() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(false);
    assertTrue(setup.ensure(() -> CompletableFuture.completedFuture(null)).get());
    CompletableFuture<Boolean> first = setup.ensure(mustNotRun());
    // A caller corrupting its result doesn't affect others, in this or any other execution
    first.obtrudeValue(true);
    assertFalse(setup.ensure(mustNotRun()).get());
    RuntimeStateSetupPrm other = RuntimeStateSetupPrm.of(false);
    assertTrue(other.ensure(() -> CompletableFuture.completedFuture(null)).get());
    assertFalse(other.ensure(mustNotRun()).get());
  }

  @Test
  void failedSetupKeepsTheKeyForARetry() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(true);
    IllegalStateException thrown = new IllegalStateException("can't connect");
    assertSame(thrown, failure(setup.ensure(() -> { throw thrown; })));
    assertFalse(setup.isDone());

    IllegalStateException failedAsync = new IllegalStateException("connection refused");
    assertSame(failedAsync, failure(setup.ensure(() -> CompletableFuture.failedFuture(failedAsync))));
    assertFalse(setup.isDone());

    assertTrue(failure(setup.ensure(() -> null)) instanceof NullPointerException);
    assertFalse(setup.isDone());

    AtomicInteger runs = new AtomicInteger();
    assertTrue(setup.ensure(counting(runs)).get());
    assertEquals(1, runs.get());
    assertTrue(setup.isDone());
  }

  @Test
  void callsDuringARunningSetupShareItWithoutBlocking() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(true);
    CompletableFuture<Void> connecting = new CompletableFuture<>();
    CompletableFuture<Boolean> first = setup.ensure(() -> connecting);
    // Returns at once, without waiting for the running setup, and doesn't start another one
    CompletableFuture<Boolean> second = setup.ensure(mustNotRun());
    assertFalse(first.isDone());
    assertFalse(second.isDone());
    assertFalse(setup.isDone(), "done only once set up");

    connecting.complete(null);
    assertTrue(first.get(10, TimeUnit.SECONDS));
    assertFalse(second.get(10, TimeUnit.SECONDS));
    assertTrue(setup.isDone());
  }

  @Test
  void aFailedRunningSetupFailsItsSharersAndCanBeRetried() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(true);
    CompletableFuture<Void> connecting = new CompletableFuture<>();
    CompletableFuture<Boolean> first = setup.ensure(() -> connecting);
    CompletableFuture<Boolean> second = setup.ensure(mustNotRun());

    IllegalStateException refused = new IllegalStateException("connection refused");
    connecting.completeExceptionally(refused);
    assertSame(refused, failure(first));
    assertSame(refused, failure(second));
    assertFalse(setup.isDone());

    AtomicInteger runs = new AtomicInteger();
    assertTrue(setup.ensure(counting(runs)).get());
    assertEquals(1, runs.get());
  }

  @Test
  void callsFromAnotherThreadDuringTheSetupCallAreNotRejected() throws Exception {
    RuntimeStateSetupPrm setup = RuntimeStateSetupPrm.of(true);
    CountDownLatch inSetup = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<CompletableFuture<Boolean>> first =
        CompletableFuture.supplyAsync(
            () ->
                setup.ensure(
                    () -> {
                      inSetup.countDown();
                      await(release);
                      return CompletableFuture.completedFuture(null);
                    }));
    assertTrue(inSetup.await(10, TimeUnit.SECONDS));
    // Another thread, while the setup is being called: shares the running setup, without waiting
    CompletableFuture<Boolean> second = setup.ensure(mustNotRun());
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
class RS_Runtime {
  @Nullable volatile String connection;
}

@GlobalFunctionContainer
class RS_Globals {
  @GlobalFunction
  static CompletableFuture<Void> setUpRuntime(
      @In List<String> log, @In RS_Runtime runtime, @RuntimeStateSetup RuntimeStateSetupPrm setup) {
    log.add("global ensure " + setup.isDone());
    // Sets up asynchronously: the Flow continues once it's done
    return setup
        .ensure(
            () ->
                CompletableFuture.runAsync(
                    () -> {
                      runtime.connection = "set up";
                      log.add("set up");
                    },
                    CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS)))
        .thenApply(ran -> null);
  }
}

@FlowType(firstStep = "prepare")
class RS_Flow {
  @State final List<String> log = Collections.synchronizedList(new ArrayList<>());
  @State final RS_Runtime runtime = new RS_Runtime();

  @StepFunction(transit = "afterPrepare")
  static void prepare(
      @In List<String> log, @In RS_Runtime runtime, @RuntimeStateSetup RuntimeStateSetupPrm setup) {
    log.add("step prepare " + setup.isDone() + " " + setup.wasResumed());
    throw new IllegalStateException("boom");
  }

  @TransitFunction
  static Transition afterPrepare(
      @InRetOrException ReturnValueOrException<Void> ret,
      @In List<String> log,
      @RuntimeStateSetup RuntimeStateSetupPrm setup,
      @StepRef Transition setUp) {
    log.add("transit-on-exception prepare " + setup.isDone());
    return setUp;
  }

  @StepCall(globalFunctionContainer = RS_Globals.class, globalFunctionName = "setUpRuntime", transit = "afterSetUp")
  static void setUp(@In List<String> log, @In RS_Runtime runtime, @RuntimeStateSetup RuntimeStateSetupPrm setup) {}

  @TransitFunction
  static Transition afterSetUp(
      @In List<String> log, @RuntimeStateSetup RuntimeStateSetupPrm setup, @StepRef Transition work) {
    log.add("transit ensure " + setup.isDone());
    return work;
  }

  @SimpleStepFunction
  static Transition work(
      @In List<String> log,
      @In RS_Runtime runtime,
      @RuntimeStateSetup RuntimeStateSetupPrm setup,
      @Terminal Transition end) {
    log.add("work " + setup.isDone() + " " + setup.wasResumed() + " " + runtime.connection);
    return end;
  }
}

/** Two independent parts of runtime state: Steps set up only the parts they need. */
@FlowType(firstStep = "connect")
class RS_KeyedFlow {
  enum Key {
    CONNECTION,
    SUBSCRIPTION
  }

  static final AtomicInteger connects = new AtomicInteger();
  static final AtomicInteger subscribes = new AtomicInteger();

  @State final List<String> log = Collections.synchronizedList(new ArrayList<>());
  @State final RS_Runtime runtime = new RS_Runtime();

  static CompletableFuture<Boolean> connection(RS_Runtime runtime, RuntimeStateSetupPrm setup) {
    return setup.ensure(
        Key.CONNECTION,
        () -> {
          connects.incrementAndGet();
          runtime.connection = "connected";
          return CompletableFuture.completedFuture(null);
        });
  }

  @SimpleStepFunction
  static CompletableFuture<Transition> connect(
      @In RS_Runtime runtime, @RuntimeStateSetup RuntimeStateSetupPrm setup, @StepRef Transition subscribe) {
    return connection(runtime, setup).thenApply(ran -> subscribe);
  }

  @SimpleStepFunction
  static CompletableFuture<Transition> subscribe(
      @In RS_Runtime runtime, @RuntimeStateSetup RuntimeStateSetupPrm setup, @StepRef Transition publish) {
    return connection(runtime, setup)
        .thenCompose(
            ran ->
                setup.ensure(
                    Key.SUBSCRIPTION,
                    () -> {
                      subscribes.incrementAndGet();
                      return CompletableFuture.completedFuture(null);
                    }))
        .thenApply(ran -> publish);
  }

  @SimpleStepFunction
  static CompletableFuture<Transition> publish(
      @In List<String> log,
      @In RS_Runtime runtime,
      @RuntimeStateSetup RuntimeStateSetupPrm setup,
      @Terminal Transition end) {
    return connection(runtime, setup)
        .thenApply(
            ran -> {
              log.add("publish " + runtime.connection);
              return end;
            });
  }
}

@FlowType(firstStep = "step")
@EventProfiles({RS_EventProfile.class})
class RS_EventFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "RS_EventProfile")
class RS_EventProfile {
  public RS_EventProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW)
  static void event(@RuntimeStateSetup RuntimeStateSetupPrm setup) {}
}

@GlobalFunctionContainer
class RS_EventGlobals {
  @GlobalFunction
  static void event(@RuntimeStateSetup RuntimeStateSetupPrm setup) {}
}

@FlowType(firstStep = "step")
@EventProfiles({RS_EventCallProfile.class})
class RS_EventCallFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "RS_EventCallProfile")
class RS_EventCallProfile {
  public RS_EventCallProfile() {}

  @EventCall(globalFunctionContainer = RS_EventGlobals.class, globalFunctionName = "event", types = EventType.BEFORE_FLOW)
  static void event(@RuntimeStateSetup RuntimeStateSetupPrm setup) {}
}

@FlowType(firstStep = "only")
class RS_WrongTypeFlow {
  @SimpleStepFunction
  static Transition only(@RuntimeStateSetup boolean setup, @Terminal Transition end) {
    return end;
  }
}
