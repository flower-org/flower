package com.flower.resume;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.functions.TransitFunction;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.events.FlowException;
import com.flower.anno.params.events.FlowInfo;
import com.flower.anno.params.events.InFromFlow;
import com.flower.anno.params.events.StepInfo;
import com.flower.anno.params.events.TransitionInfo;
import com.flower.anno.params.common.In;
import com.flower.anno.params.step.FlowRepo;
import com.flower.anno.params.transit.InRet;
import com.flower.anno.params.transit.InRetOrException;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowAlreadyRunningException;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowId;
import com.flower.conf.FlowRepoPrm;
import com.flower.conf.FlowInfoPrm;
import com.flower.conf.FlowResume;
import com.flower.conf.FlowResumer;
import com.flower.conf.InOutPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.ReturnValueOrException;
import com.flower.conf.StepInfoPrm;
import com.flower.conf.Transition;
import com.flower.conf.UnattachedEventProfileStates;
import com.flower.engine.Flower;
import com.flower.engine.FlowerId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/** Starting a Flow right after any Event continues exactly as an uninterrupted run would. */
public class ResumeFromEventTest {
  static final Duration DELAY = Duration.ofMillis(30);

  /** An Event as recorded by ResumeRecorder, with the Flow state when it fired. */
  static final class Recorded {
    final EventType event;
    @Nullable final String step;
    @Nullable final String nextStep;
    final boolean terminal;
    @Nullable final Duration delay;
    @Nullable final String started;
    @Nullable final String outcome;
    final int iterations;
    final long nanos = System.nanoTime();

    Recorded(
        EventType event,
        @Nullable String step,
        @Nullable Transition transition,
        @Nullable String started,
        @Nullable String outcome,
        @Nullable Integer iterations) {
      this.event = event;
      this.step = step;
      this.nextStep = transition == null ? null : transition.stepName();
      this.terminal = transition != null && transition.isTerminal();
      this.delay = transition == null ? null : transition.delay();
      this.started = started;
      this.outcome = outcome;
      this.iterations = iterations == null ? 0 : iterations;
    }

    boolean hasTransition() {
      return nextStep != null || terminal;
    }

    @Override
    public String toString() {
      return event
          + (step == null ? "" : " " + step)
          + (hasTransition() ? " -> " + (terminal ? "END" : nextStep) + (delay == null ? "" : " +" + delay) : "")
          + " {" + started + ", " + outcome + ", " + iterations + "}";
    }
  }

  static final Map<String, List<Recorded>> RECORDED = new ConcurrentHashMap<>();

  static void record(FlowInfoPrm flow, Recorded recorded) {
    RECORDED.computeIfAbsent(flow.flowId().toString(), id -> Collections.synchronizedList(new ArrayList<>()))
        .add(recorded);
  }

  static List<String> recorded(Object flowId) {
    List<Recorded> records = RECORDED.getOrDefault(flowId.toString(), List.of());
    synchronized (records) {
      return records.stream().map(Recorded::toString).collect(Collectors.toList());
    }
  }

  static List<Recorded> records(Object flowId) {
    List<Recorded> records = RECORDED.getOrDefault(flowId.toString(), List.of());
    synchronized (records) {
      return new ArrayList<>(records);
    }
  }

  static Flower flower() {
    Flower flower = new Flower();
    flower.registerFlow(ResumeTestFlow.class);
    flower.registerEventProfile(ResumeRecorder.class);
    flower.registerEventProfile(ResumeCounter.class);
    flower.initialize();
    return flower;
  }

  static ResumeTestFlow state(Recorded recorded) {
    ResumeTestFlow state = new ResumeTestFlow();
    state.started = recorded.started;
    state.outcome = recorded.outcome;
    state.iterations = recorded.iterations;
    return state;
  }

  static void withTransition(FlowResume.Builder<ResumeTestFlow> builder, Recorded transit) {
    if (transit.terminal) {
      builder.terminal(transit.delay);
    } else {
      builder.nextStep(transit.nextStep, transit.delay);
    }
  }

  @Test
  void resumingAfterEveryEventContinuesLikeAnUninterruptedRun() throws Exception {
    Flower flower = flower();
    FlowFuture<ResumeTestFlow> full = flower.getFlowExec(ResumeTestFlow.class).runFlow(new ResumeTestFlow());
    ResumeTestFlow fullState = full.getFuture().get(10, TimeUnit.SECONDS);
    List<Recorded> run = new ArrayList<>(RECORDED.get(full.getFlowId().toString()));
    List<String> runStrings = recorded(full.getFlowId());
    // BEFORE_FLOW; start, risky: 8 Events each; loop: 7 + 7 (2 iterations); finish: 8; AFTER_FLOW
    assertEquals(40, run.size(), String.join("\n", runStrings));

    FlowResumer<ResumeTestFlow> resumer = flower.getFlowResumer(ResumeTestFlow.class);
    for (int i = 0; i < run.size(); i++) {
      Recorded at = run.get(i);
      FlowResume.Builder<ResumeTestFlow> resume = FlowResume.after(at.event, state(at));
      if (at.step != null) {
        resume.step(at.step);
      }
      switch (at.event) {
        case AFTER_EXEC:
        case BEFORE_TRANSIT:
          if ("start".equals(at.step)) {
            resume.stepReturnValue("started");
          } else if ("risky".equals(at.step)) {
            resume.stepException(new IllegalStateException("boom"));
          } else if ("loop".equals(at.step)) {
            withTransition(resume, nextAfterTransit(run, i));
          }
          break;
        case AFTER_TRANSIT:
        case AFTER_STEP_ITERATION:
        case AFTER_STEP:
          // These Events get the Transition (@TransitionInfo), so each record has what resuming needs
          withTransition(resume, at);
          break;
        default:
          break;
      }

      FlowFuture<ResumeTestFlow> resumed = resumer.resume(resume.build());
      ResumeTestFlow resumedState = resumed.getFuture().get(10, TimeUnit.SECONDS);

      String what = "resumed after #" + i + " " + at;
      assertEquals(runStrings.subList(i + 1, run.size()), recorded(resumed.getFlowId()), what);
      assertEquals(fullState.started, resumedState.started, what);
      assertEquals(fullState.outcome, resumedState.outcome, what);
      assertEquals(fullState.iterations, resumedState.iterations, what);
    }
  }

  static Recorded nextAfterTransit(List<Recorded> run, int from) {
    for (int i = from; i < run.size(); i++) {
      if (run.get(i).event == EventType.AFTER_TRANSIT) return run.get(i);
    }
    throw new AssertionError("No AFTER_TRANSIT after #" + from);
  }

  @Test
  void givenEventProfileStatesAreUsed() throws Exception {
    ResumeCounter counter = new ResumeCounter();
    counter.iterationsSeen = 100;
    ResumeTestFlow state = new ResumeTestFlow();
    state.iterations = 1;

    FlowFuture<ResumeTestFlow> resumed =
        flower()
            .getFlowResumer(ResumeTestFlow.class)
            .resume(
                FlowResume.after(EventType.AFTER_STEP_ITERATION, state)
                    .step("loop")
                    .nextStep("loop")
                    .eventProfileState(counter)
                    .build());
    resumed.getFuture().get(10, TimeUnit.SECONDS);

    // BEFORE_STEP_ITERATION of the 2nd loop iteration, and of finish
    assertEquals(102, counter.iterationsSeen);
  }

  @Test
  void givenFlowIdIsUsed() throws Exception {
    FlowerId flowId = new FlowerId();
    FlowFuture<ResumeTestFlow> resumed =
        flower()
            .getFlowResumer(ResumeTestFlow.class)
            .resume(FlowResume.after(EventType.AFTER_FLOW, new ResumeTestFlow()).flowId(flowId).build());

    assertSame(flowId, resumed.getFlowId());
    resumed.getFuture().get(10, TimeUnit.SECONDS);
  }

  /** With its id given, a Flow that never ran runs as any new one: every Event, BEFORE_FLOW first. */
  @Test
  void aStartedFlowRunsLikeAnyOther() throws Exception {
    Flower flower = flower();
    FlowFuture<ResumeTestFlow> run = flower.getFlowExec(ResumeTestFlow.class).runFlow(new ResumeTestFlow());
    run.getFuture().get(10, TimeUnit.SECONDS);

    FlowerId flowId = new FlowerId();
    ResumeCounter counter = new ResumeCounter();
    FlowFuture<ResumeTestFlow> started =
        flower
            .getFlowResumer(ResumeTestFlow.class)
            .start(flowId, new ResumeTestFlow(), Map.of(ResumeCounter.class, counter), null);
    assertSame(flowId, started.getFlowId());
    assertEquals(2, started.getFuture().get(10, TimeUnit.SECONDS).iterations);
    assertEquals(40, recorded(flowId).size());
    assertEquals(recorded(run.getFlowId()), recorded(flowId));
    assertEquals(5, counter.iterationsSeen);
  }

  /** A child FlowType's state runs as the child, as with runFlow. */
  @Test
  void aStartedChildFlowRunsAsItself() throws Exception {
    Flower flower = new Flower();
    flower.registerFlow(ResumeTestFlow.class, ResumeChildFlow.class);
    flower.registerEventProfile(ResumeRecorder.class);
    flower.registerEventProfile(ResumeCounter.class);
    flower.initialize();
    ResumeTestFlow result =
        flower
            .getFlowResumer(ResumeTestFlow.class)
            .start(new FlowerId(), new ResumeChildFlow(), Map.of(), null)
            .getFuture()
            .get(10, TimeUnit.SECONDS);
    assertEquals("child finish", ((ResumeChildFlow) result).childMark);
  }

  /** Until it's due no Event fires, but it's running: another start or resume with its id is refused. */
  @Test
  void aDelayedStartFiresNothingUntilItsDue() throws Exception {
    Flower flower = flower();
    FlowResumer<ResumeTestFlow> resumer = flower.getFlowResumer(ResumeTestFlow.class);
    FlowerId flowId = new FlowerId();
    long before = System.nanoTime();
    FlowFuture<ResumeTestFlow> started =
        resumer.start(flowId, new ResumeTestFlow(), Map.of(), Duration.ofMillis(300));
    assertThrows(
        FlowAlreadyRunningException.class, () -> resumer.start(flowId, new ResumeTestFlow(), Map.of(), null));
    started.getFuture().get(10, TimeUnit.SECONDS);
    Recorded first = records(flowId).get(0);
    assertEquals(EventType.BEFORE_FLOW, first.event);
    assertTrue(first.nanos - before >= Duration.ofMillis(290).toNanos(), "too early");
    assertEquals(40, records(flowId).size());
  }

  @Test
  void invalidStartsAreRejected() {
    FlowResumer<ResumeTestFlow> resumer = flower().getFlowResumer(ResumeTestFlow.class);
    assertThrows(
        IllegalArgumentException.class,
        () -> resumer.start(new FlowerId(), new ResumeTestFlow(), Map.of(), Duration.ofMillis(-1)));
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                resumer.start(
                    new FlowerId(),
                    new ResumeTestFlow(),
                    Map.of(NotAttachedProfile.class, new NotAttachedProfile()),
                    null));
    assertTrue(e.getMessage().contains("is not attached to the Flow"), e.getMessage());
  }

  @Test
  void afterFlowExceptionFailsWithTheExceptionWithoutEvents() {
    IllegalStateException failure = new IllegalStateException("failed before");
    FlowFuture<ResumeTestFlow> resumed =
        flower()
            .getFlowResumer(ResumeTestFlow.class)
            .resume(FlowResume.after(EventType.FLOW_EXCEPTION, new ResumeTestFlow()).flowException(failure).build());

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> resumed.getFuture().get(10, TimeUnit.SECONDS));
    assertSame(failure, e.getCause());
    assertEquals(List.of(), recorded(resumed.getFlowId()));
  }

  @Test
  void resumingARunningFlowIdIsRejected() {
    Flower flower = flower();
    FlowResumer<ResumeTestFlow> resumer = flower.getFlowResumer(ResumeTestFlow.class);
    FlowerId flowId = new FlowerId();
    resumer.resume(
        FlowResume.after(EventType.AFTER_STEP_ITERATION, new ResumeTestFlow())
            .flowId(flowId)
            .step("loop")
            .nextStep("loop", Duration.ofSeconds(5))
            .build());

    FlowAlreadyRunningException e =
        assertThrows(
            FlowAlreadyRunningException.class,
            () -> resumer.resume(FlowResume.after(EventType.AFTER_FLOW, new ResumeTestFlow()).flowId(flowId).build()));
    assertTrue(e.getMessage().contains("already running"), e.getMessage());
    assertEquals(flowId, e.flowId());
    flower.shutdownScheduler();
  }

  @Test
  void invalidResumesAreRejected() {
    FlowResumer<ResumeTestFlow> resumer = flower().getFlowResumer(ResumeTestFlow.class);
    ResumeTestFlow state = new ResumeTestFlow();
    Map<String, FlowResume.Builder<ResumeTestFlow>> invalid = new LinkedHashMap<>();
    invalid.put("needs a step", FlowResume.after(EventType.BEFORE_EXEC, state));
    invalid.put("unknown step [nope]", FlowResume.after(EventType.BEFORE_EXEC, state).step("nope"));
    invalid.put("can't have a step", FlowResume.after(EventType.BEFORE_FLOW, state).step("start"));
    invalid.put(
        "can't have a Transition",
        FlowResume.after(EventType.BEFORE_EXEC, state).step("start").nextStep("risky"));
    invalid.put("needs a Transition", FlowResume.after(EventType.AFTER_STEP_ITERATION, state).step("loop"));
    invalid.put(
        "unknown next step [nope]",
        FlowResume.after(EventType.AFTER_TRANSIT, state).step("loop").nextStep("nope"));
    invalid.put(
        "the same step [loop]",
        FlowResume.after(EventType.AFTER_STEP, state).step("loop").nextStep("loop"));
    invalid.put(
        "doesn't catch exceptions",
        FlowResume.after(EventType.AFTER_EXEC, state).step("start").stepException(new RuntimeException()));
    invalid.put(
        "can't have a step return value (a Simple Step has a Transition instead)",
        FlowResume.after(EventType.AFTER_EXEC, state).step("loop").stepReturnValue("x"));
    invalid.put(
        "can't have a step return value",
        FlowResume.after(EventType.BEFORE_EXEC, state).step("start").stepReturnValue("x"));
    invalid.put(
        "can't have a step exception",
        FlowResume.after(EventType.AFTER_STEP, state)
            .step("risky")
            .nextStep("loop")
            .stepException(new RuntimeException()));
    invalid.put("needs a flow exception", FlowResume.after(EventType.FLOW_EXCEPTION, state));
    invalid.put(
        "can't have a flow exception",
        FlowResume.after(EventType.AFTER_FLOW, state).flowException(new RuntimeException()));
    invalid.put(
        "is not attached to the Flow",
        FlowResume.after(EventType.AFTER_FLOW, state).eventProfileState(new NotAttachedProfile()));

    invalid.forEach(
        (message, resume) -> {
          IllegalArgumentException e =
              assertThrows(IllegalArgumentException.class, () -> resumer.resume(resume.build()), message);
          assertTrue(e.getMessage().contains(message), message + " / " + e.getMessage());
        });
  }

  /** Collects what's logged on UnattachedEventProfileStates.LOGGER while it's open. */
  static final class CapturedLog implements AutoCloseable {
    final List<LogRecord> records = Collections.synchronizedList(new ArrayList<>());
    final Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            records.add(record);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };

    CapturedLog() {
      UnattachedEventProfileStates.LOGGER.addHandler(handler);
    }

    @Override
    public void close() {
      UnattachedEventProfileStates.LOGGER.removeHandler(handler);
    }
  }

  static void assertWarnedUnattached(CapturedLog log, Class<?> eventProfile, String flowName, FlowId flowId) {
    assertEquals(1, log.records.size(), log.records.toString());
    LogRecord record = log.records.get(0);
    assertEquals(Level.WARNING, record.getLevel());
    for (String part :
        List.of(
            "Flow [" + flowName + "]",
            "FlowId [" + flowId + "]",
            "EventProfile [" + eventProfile.getName() + "] is not attached")) {
      assertTrue(record.getMessage().contains(part), record.getMessage());
    }
  }

  @Test
  void unattachedEventProfileStatesAreDroppedWithAWarningIfConfigured() throws Exception {
    Flower flower = flower();
    assertEquals(UnattachedEventProfileStates.FAIL, flower.getUnattachedEventProfileStates());
    flower.setUnattachedEventProfileStates(UnattachedEventProfileStates.WARN);
    assertEquals(UnattachedEventProfileStates.WARN, flower.getUnattachedEventProfileStates());
    FlowResumer<ResumeTestFlow> resumer = flower.getFlowResumer(ResumeTestFlow.class);
    ResumeCounter counter = new ResumeCounter();
    ResumeTestFlow state = new ResumeTestFlow();
    state.iterations = 1;
    FlowerId flowId = new FlowerId();

    try (CapturedLog log = new CapturedLog()) {
      // Rejected for another reason: no warning
      assertThrows(
          IllegalArgumentException.class,
          () ->
              resumer.resume(
                  FlowResume.after(EventType.BEFORE_EXEC, state).eventProfileState(new NotAttachedProfile()).build()));
      assertEquals(List.of(), log.records);

      FlowFuture<ResumeTestFlow> resumed =
          resumer.resume(
              FlowResume.after(EventType.AFTER_STEP_ITERATION, state)
                  .flowId(flowId)
                  .step("loop")
                  .nextStep("loop")
                  .eventProfileState(counter)
                  .eventProfileState(new NotAttachedProfile())
                  .build());
      assertEquals(2, resumed.getFuture().get(10, TimeUnit.SECONDS).iterations);
      assertWarnedUnattached(log, NotAttachedProfile.class, ResumeTestFlow.class.getName(), flowId);
    }
    assertEquals(2, counter.iterationsSeen);

    // Can be changed back at any time
    flower.setUnattachedEventProfileStates(UnattachedEventProfileStates.FAIL);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            resumer.resume(
                FlowResume.after(EventType.AFTER_FLOW, new ResumeTestFlow())
                    .eventProfileState(new NotAttachedProfile())
                    .build()));
  }

  static Flower childFlower() {
    Flower flower = new Flower();
    flower.registerFlow(ResumeTestFlow.class, ResumeChildFlow.class);
    flower.registerEventProfile(ResumeRecorder.class);
    flower.registerEventProfile(ResumeCounter.class);
    flower.initialize();
    return flower;
  }

  /**
   * EventProfiles aren't inherited: the FlowSuperType's are not attached to a FlowSubType, whichever resumer is used.
   */
  @Test
  void parentEventProfileStatesAreNotAttachedToAChildFlow() {
    Flower flower = childFlower();
    assertEquals(Set.of(), flower.getEventProfiles(ResumeChildFlow.class));

    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                flower
                    .getFlowResumer(ResumeTestFlow.class)
                    .resume(
                        FlowResume.<ResumeTestFlow>after(EventType.AFTER_FLOW, new ResumeChildFlow())
                            .eventProfileState(new ResumeCounter())
                            .build()));
    assertTrue(e.getMessage().contains("Flow [" + ResumeChildFlow.class.getName() + "]"), e.getMessage());
    assertTrue(
        e.getMessage().contains("EventProfile [" + ResumeCounter.class.getName() + "] is not attached"),
        e.getMessage());
  }

  @Test
  void parentEventProfileStatesAreDroppedForAChildFlowWithAWarningIfConfigured() throws Exception {
    Flower flower = childFlower();
    flower.setUnattachedEventProfileStates(UnattachedEventProfileStates.WARN);
    ResumeCounter counter = new ResumeCounter();
    FlowerId flowId = new FlowerId();

    try (CapturedLog log = new CapturedLog()) {
      FlowFuture<ResumeTestFlow> resumed =
          flower
              .getFlowResumer(ResumeTestFlow.class)
              .resume(
                  FlowResume.<ResumeTestFlow>after(EventType.BEFORE_STEP, new ResumeChildFlow())
                      .flowId(flowId)
                      .step("finish")
                      .eventProfileState(counter)
                      .build());
      ResumeTestFlow state = resumed.getFuture().get(10, TimeUnit.SECONDS);
      assertEquals("child finish", ((ResumeChildFlow) state).childMark);
      assertWarnedUnattached(log, ResumeCounter.class, ResumeChildFlow.class.getName(), flowId);
    }
    assertEquals(0, counter.iterationsSeen);
  }

  @Test
  void onlyEventProfilesAreAcceptedAsEventProfileStates() {
    FlowResume.Builder<ResumeTestFlow> builder = FlowResume.after(EventType.AFTER_FLOW, new ResumeTestFlow());
    ResumeCounter anonymousSubclass = new ResumeCounter() {};
    for (Object notAnEventProfile : List.of(new Object(), "state", anonymousSubclass)) {
      IllegalArgumentException e =
          assertThrows(IllegalArgumentException.class, () -> builder.eventProfileState(notAnEventProfile));
      assertTrue(e.getMessage().contains("isn't an EventProfile"), e.getMessage());
    }
    builder.eventProfileState(new ResumeCounter());
  }

  @Test
  void builderRejectsDoubleSetsAndNegativeDelays() {
    FlowResume.Builder<ResumeTestFlow> builder = FlowResume.after(EventType.AFTER_STEP, new ResumeTestFlow());
    builder.step("loop").stepReturnValue(null).nextStep("finish").eventProfileState(new ResumeCounter());

    assertThrows(IllegalStateException.class, () -> builder.step("start"));
    assertThrows(IllegalStateException.class, () -> builder.stepException(new RuntimeException()));
    assertThrows(IllegalStateException.class, () -> builder.terminal());
    assertThrows(IllegalStateException.class, () -> builder.eventProfileState(new ResumeCounter()));
    assertThrows(
        IllegalArgumentException.class,
        () -> FlowResume.after(EventType.AFTER_STEP, new ResumeTestFlow()).nextStep("loop", Duration.ofMillis(-1)));
  }

  // ---------------- Failures after resume ----------------

  static final Map<String, Throwable> FAILURES = new ConcurrentHashMap<>();

  static Flower failureFlower() {
    Flower flower = new Flower();
    flower.registerFlow(ResumeFailureFlow.class);
    flower.registerEventProfile(FailureRecorder.class);
    flower.initialize();
    return flower;
  }

  static void assertFailsWith(FlowFuture<?> resumed, String message) {
    ExecutionException e =
        assertThrows(ExecutionException.class, () -> resumed.getFuture().get(10, TimeUnit.SECONDS), message);
    assertTrue(messages(e).contains(message), message + " / " + messages(e));
    Throwable recorded = FAILURES.get(resumed.getFlowId().toString());
    assertTrue(recorded != null && messages(recorded).contains(message), "FLOW_EXCEPTION with " + message);
  }

  static List<String> messages(Throwable t) {
    List<String> messages = new ArrayList<>();
    for (Throwable cause = t; cause != null; cause = cause.getCause()) {
      messages.add(cause.getMessage());
    }
    return messages;
  }

  @Test
  void failuresAfterResumeRunFlowException() {
    FlowResumer<ResumeFailureFlow> resumer = failureFlower().getFlowResumer(ResumeFailureFlow.class);

    // Step Function throws, its Transit Function doesn't catch
    assertFailsWith(
        resumer.resume(FlowResume.after(EventType.BEFORE_EXEC, new ResumeFailureFlow()).step("explode").build()),
        "step failed");

    // Transit Function throws
    assertFailsWith(
        resumer.resume(
            FlowResume.after(EventType.AFTER_EXEC, new ResumeFailureFlow())
                .step("explode")
                .stepReturnValue("bad")
                .build()),
        "transit failed");

    // FINALIZER of the first Event after the start point throws
    ResumeFailureFlow finalizerFails = new ResumeFailureFlow();
    finalizerFails.finalizerFails = true;
    assertFailsWith(
        resumer.resume(
            FlowResume.after(EventType.AFTER_TRANSIT, finalizerFails).step("calm").terminal().build()),
        "finalizer failed");
  }

  // ---------------- Delays after resume ----------------

  static final Duration LONG_DELAY = Duration.ofMillis(400);

  static long millisSince(long startNanos, Recorded recorded) {
    return TimeUnit.NANOSECONDS.toMillis(recorded.nanos - startNanos);
  }

  static void assertDelayed(long startNanos, Recorded recorded) {
    long ms = millisSince(startNanos, recorded);
    assertTrue(
        ms >= LONG_DELAY.toMillis() - 10 && ms < 2 * LONG_DELAY.toMillis(),
        recorded + " after " + ms + " ms, expected about " + LONG_DELAY.toMillis());
  }

  static void assertImmediate(long startNanos, Recorded recorded) {
    long ms = millisSince(startNanos, recorded);
    assertTrue(ms < LONG_DELAY.toMillis() / 2, recorded + " after " + ms + " ms, expected right away");
  }

  @Test
  void remainingDelayIsWaitedAfterResume() throws Exception {
    FlowResumer<ResumeTestFlow> resumer = flower().getFlowResumer(ResumeTestFlow.class);
    ResumeTestFlow looping = new ResumeTestFlow();
    looping.iterations = 1;

    // Same Step again: the next iteration starts after the delay
    long start = System.nanoTime();
    FlowFuture<ResumeTestFlow> resumed =
        resumer.resume(
            FlowResume.after(EventType.AFTER_STEP_ITERATION, looping).step("loop").nextStep("loop", LONG_DELAY).build());
    resumed.getFuture().get(10, TimeUnit.SECONDS);
    List<Recorded> records = records(resumed.getFlowId());
    assertEquals("BEFORE_STEP_ITERATION loop {null, null, 1}", records.get(0).toString());
    assertDelayed(start, records.get(0));

    // After AFTER_TRANSIT: AFTER_STEP_ITERATION right away, then the delay
    start = System.nanoTime();
    resumed =
        resumer.resume(
            FlowResume.after(EventType.AFTER_TRANSIT, looping).step("loop").nextStep("loop", LONG_DELAY).build());
    resumed.getFuture().get(10, TimeUnit.SECONDS);
    records = records(resumed.getFlowId());
    assertEquals(EventType.AFTER_STEP_ITERATION, records.get(0).event);
    assertImmediate(start, records.get(0));
    assertEquals(EventType.BEFORE_STEP_ITERATION, records.get(1).event);
    assertDelayed(start, records.get(1));

    // After AFTER_STEP: the next Step is entered after the delay
    start = System.nanoTime();
    resumed =
        resumer.resume(
            FlowResume.after(EventType.AFTER_STEP, new ResumeTestFlow()).step("start").nextStep("risky", LONG_DELAY).build());
    resumed.getFuture().get(10, TimeUnit.SECONDS);
    records = records(resumed.getFlowId());
    assertEquals("BEFORE_STEP risky {null, null, 0}", records.get(0).toString());
    assertDelayed(start, records.get(0));

    // Terminal: AFTER_STEP right away, AFTER_FLOW after the delay
    start = System.nanoTime();
    resumed =
        resumer.resume(
            FlowResume.after(EventType.AFTER_STEP_ITERATION, new ResumeTestFlow()).step("finish").terminal(LONG_DELAY).build());
    resumed.getFuture().get(10, TimeUnit.SECONDS);
    records = records(resumed.getFlowId());
    assertEquals(List.of(EventType.AFTER_STEP, EventType.AFTER_FLOW), List.of(records.get(0).event, records.get(1).event));
    assertImmediate(start, records.get(0));
    assertDelayed(start, records.get(1));
  }

  // ---------------- Flow inheritance ----------------

  @Test
  void resumingASubclassStateRunsTheSubclassFlowWithTheGivenFlowId() throws Exception {
    Flower flower = new Flower();
    flower.registerFlow(ResumeTestFlow.class, ResumeChildFlow.class);
    flower.registerEventProfile(ResumeRecorder.class);
    flower.registerEventProfile(ResumeCounter.class);
    flower.initialize();

    FlowerId flowId = new FlowerId();
    FlowFuture<ResumeTestFlow> resumed =
        flower
            .getFlowResumer(ResumeTestFlow.class)
            .resume(
                FlowResume.<ResumeTestFlow>after(EventType.BEFORE_STEP, new ResumeChildFlow())
                    .step("finish")
                    .flowId(flowId)
                    .build());
    ResumeTestFlow state = resumed.getFuture().get(10, TimeUnit.SECONDS);

    assertSame(flowId, resumed.getFlowId());
    assertTrue(state instanceof ResumeChildFlow);
    assertEquals("child finish", ((ResumeChildFlow) state).childMark);
  }

  // ---------------- @FlowRepo ----------------

  @Test
  void resumedFlowsCanBeFoundWithFlowRepo() throws Exception {
    Flower flower = new Flower();
    flower.registerFlow(ResumeTestFlow.class, RepoLookupFlow.class);
    flower.registerEventProfile(ResumeRecorder.class);
    flower.registerEventProfile(ResumeCounter.class);
    flower.initialize();
    FlowResumer<ResumeTestFlow> resumer = flower.getFlowResumer(ResumeTestFlow.class);

    // Completed right away (after AFTER_FLOW)
    ResumeTestFlow finished = new ResumeTestFlow();
    finished.outcome = "done";
    FlowFuture<ResumeTestFlow> instant = resumer.resume(FlowResume.after(EventType.AFTER_FLOW, finished).build());
    instant.getFuture().get(10, TimeUnit.SECONDS);
    assertEquals("found done", lookUp(flower, instant.getFlowId()));

    // Still running (waiting for its delay) when looked up
    ResumeTestFlow running = new ResumeTestFlow();
    running.outcome = "later";
    FlowFuture<ResumeTestFlow> delayed =
        resumer.resume(
            FlowResume.after(EventType.AFTER_STEP, running).step("finish").terminal(LONG_DELAY).build());
    assertEquals("found later", lookUp(flower, delayed.getFlowId()));
  }

  static String lookUp(Flower flower, FlowId flowId) throws Exception {
    RepoLookupFlow lookup =
        flower.getFlowExec(RepoLookupFlow.class).runFlow(new RepoLookupFlow(flowId)).getFuture().get(10, TimeUnit.SECONDS);
    return lookup.found;
  }
}

@FlowType(firstStep = "start")
@EventProfiles({ResumeRecorder.class, ResumeCounter.class})
class ResumeTestFlow {
  @State @Nullable String started;
  @State @Nullable String outcome;
  @State int iterations;

  @StepFunction(transit = "afterStart")
  static String start() {
    return "started";
  }

  @TransitFunction
  static Transition afterStart(@InRet String ret, @Out OutPrm<String> started, @StepRef Transition risky) {
    started.setOutValue(ret);
    return risky;
  }

  @StepFunction(transit = "afterRisky")
  static String risky() {
    throw new IllegalStateException("boom");
  }

  @TransitFunction
  static Transition afterRisky(
      @InRetOrException ReturnValueOrException<String> ret, @Out OutPrm<String> outcome, @StepRef Transition loop) {
    outcome.setOutValue(
        ret.exception().map(e -> "caught " + e.getMessage()).orElseGet(() -> "returned " + ret.returnValue()));
    return loop;
  }

  @SimpleStepFunction
  static Transition loop(
      @InOut InOutPrm<Integer> iterations, @StepRef Transition loop, @StepRef Transition finish) {
    int n = iterations.getInValue() + 1;
    iterations.setOutValue(n);
    return n < 2 ? loop.setDelay(ResumeFromEventTest.DELAY) : finish;
  }

  @StepFunction(transit = "afterFinish")
  static void finish() {}

  @TransitFunction
  static Transition afterFinish(@Terminal Transition end) {
    return end.setDelay(ResumeFromEventTest.DELAY);
  }
}

/** Records every Event, with the Flow state when it fired. BLOCKING, so the records are in Event order. */
@EventProfileContainer(name = "ResumeRecorder")
class ResumeRecorder {
  public ResumeRecorder() {}

  @EventFunction(
      types = {
        EventType.BEFORE_STEP,
        EventType.BEFORE_STEP_ITERATION,
        EventType.BEFORE_EXEC,
        EventType.AFTER_EXEC,
        EventType.BEFORE_TRANSIT
      },
      concurrency = Concurrency.BLOCKING)
  static void stepEvent(
      @EventInfo EventType event,
      @StepInfo StepInfoPrm step,
      @FlowInfo FlowInfoPrm flow,
      @InFromFlow @Nullable String started,
      @InFromFlow @Nullable String outcome,
      @InFromFlow @Nullable Integer iterations) {
    ResumeFromEventTest.record(
        flow, new ResumeFromEventTest.Recorded(event, step.stepName(), null, started, outcome, iterations));
  }

  @EventFunction(
      types = {EventType.AFTER_TRANSIT, EventType.AFTER_STEP_ITERATION, EventType.AFTER_STEP},
      concurrency = Concurrency.BLOCKING)
  static void transitionEvent(
      @EventInfo EventType event,
      @StepInfo StepInfoPrm step,
      @TransitionInfo Transition transition,
      @FlowInfo FlowInfoPrm flow,
      @InFromFlow @Nullable String started,
      @InFromFlow @Nullable String outcome,
      @InFromFlow @Nullable Integer iterations) {
    ResumeFromEventTest.record(
        flow,
        new ResumeFromEventTest.Recorded(event, step.stepName(), transition, started, outcome, iterations));
  }

  @EventFunction(types = {EventType.BEFORE_FLOW, EventType.AFTER_FLOW}, concurrency = Concurrency.BLOCKING)
  static void flowEvent(
      @EventInfo EventType event,
      @FlowInfo FlowInfoPrm flow,
      @InFromFlow @Nullable String started,
      @InFromFlow @Nullable String outcome,
      @InFromFlow @Nullable Integer iterations) {
    ResumeFromEventTest.record(
        flow, new ResumeFromEventTest.Recorded(event, null, null, started, outcome, iterations));
  }
}

/** Counts Step iterations in its own state. */
@EventProfileContainer(name = "ResumeCounter")
class ResumeCounter {
  @State(init = Init.INITIALIZED) Integer iterationsSeen = 0;

  public ResumeCounter() {}

  @EventFunction(types = EventType.BEFORE_STEP_ITERATION, concurrency = Concurrency.SYNCHRONIZED)
  static void count(@InOut InOutPrm<Integer> iterationsSeen) {
    iterationsSeen.setOutValue(iterationsSeen.getInValue() + 1);
  }
}

@EventProfileContainer(name = "NotAttachedProfile")
class NotAttachedProfile {
  public NotAttachedProfile() {}
}

@FlowType(firstStep = "explode")
@EventProfiles({FailureRecorder.class})
class ResumeFailureFlow {
  @State boolean finalizerFails;

  @StepFunction(transit = "afterExplode")
  static String explode() {
    throw new IllegalStateException("step failed");
  }

  @TransitFunction
  static Transition afterExplode(@InRet String ret, @StepRef Transition calm) {
    if ("bad".equals(ret)) {
      throw new IllegalStateException("transit failed");
    }
    return calm;
  }

  @SimpleStepFunction
  static Transition calm(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FailureRecorder")
class FailureRecorder {
  public FailureRecorder() {}

  @EventFunction(types = EventType.AFTER_STEP_ITERATION, concurrency = Concurrency.FINALIZER)
  static void maybeFail(@InFromFlow @Nullable Boolean finalizerFails) {
    if (Boolean.TRUE.equals(finalizerFails)) {
      throw new IllegalStateException("finalizer failed");
    }
  }

  @EventFunction(types = EventType.FLOW_EXCEPTION, concurrency = Concurrency.BLOCKING)
  static void onFailure(@FlowException Throwable exception, @FlowInfo FlowInfoPrm flow) {
    ResumeFromEventTest.FAILURES.put(flow.flowId().toString(), exception);
  }
}

@FlowType(extendz = ResumeTestFlow.class)
class ResumeChildFlow extends ResumeTestFlow {
  @State @Nullable String childMark;

  @StepFunction(transit = "afterFinish")
  static void finish(@Out OutPrm<String> childMark) {
    childMark.setOutValue("child finish");
  }
}

/** Looks up a ResumeTestFlow by id with @FlowRepo, and records its outcome. */
@FlowType(firstStep = "lookup")
class RepoLookupFlow {
  @State final FlowId lookedUp;
  @State @Nullable String found;

  RepoLookupFlow(FlowId lookedUp) {
    this.lookedUp = lookedUp;
  }

  @SimpleStepFunction
  static CompletableFuture<Transition> lookup(
      @In FlowId lookedUp,
      @FlowRepo FlowRepoPrm<ResumeTestFlow> flows,
      @Out OutPrm<String> found,
      @Terminal Transition end) {
    CompletableFuture<ResumeTestFlow> flow = flows.getFlowFuture(lookedUp);
    if (flow == null) {
      found.setOutValue("not found");
      return CompletableFuture.completedFuture(end);
    }
    return flow.thenApply(
        state -> {
          found.setOutValue("found " + state.outcome);
          return end;
        });
  }
}
