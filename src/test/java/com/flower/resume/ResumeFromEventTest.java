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
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.functions.TransitFunction;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.events.FlowInfo;
import com.flower.anno.params.events.InFromFlow;
import com.flower.anno.params.events.StepInfo;
import com.flower.anno.params.events.TransitionInfo;
import com.flower.anno.params.transit.InRet;
import com.flower.anno.params.transit.InRetOrException;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowInfoPrm;
import com.flower.conf.FlowResume;
import com.flower.conf.FlowResumer;
import com.flower.conf.InOutPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.ReturnValueOrException;
import com.flower.conf.StepInfoPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.flower.engine.FlowerId;
import com.flower.engine.runner.step.InternalTransition;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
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

    Recorded(
        EventType event,
        @Nullable String step,
        @Nullable Transition transition,
        @Nullable String started,
        @Nullable String outcome,
        @Nullable Integer iterations) {
      this.event = event;
      this.step = step;
      InternalTransition internal = (InternalTransition) transition;
      this.nextStep = internal == null ? null : internal.getStepName();
      this.terminal = internal != null && internal.isTerminal();
      this.delay = internal == null ? null : internal.getDelay();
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
          withTransition(resume, lastAfterTransit(run, i));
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

  static Recorded lastAfterTransit(List<Recorded> run, int from) {
    for (int i = from; i >= 0; i--) {
      if (run.get(i).event == EventType.AFTER_TRANSIT) return run.get(i);
    }
    throw new AssertionError("No AFTER_TRANSIT before #" + from);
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

    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> resumer.resume(FlowResume.after(EventType.AFTER_FLOW, new ResumeTestFlow()).flowId(flowId).build()));
    assertTrue(e.getMessage().contains("already running"), e.getMessage());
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
        EventType.BEFORE_TRANSIT,
        EventType.AFTER_STEP_ITERATION,
        EventType.AFTER_STEP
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

  @EventFunction(types = EventType.AFTER_TRANSIT, concurrency = Concurrency.BLOCKING)
  static void afterTransit(
      @StepInfo StepInfoPrm step,
      @TransitionInfo Transition transition,
      @FlowInfo FlowInfoPrm flow,
      @InFromFlow @Nullable String started,
      @InFromFlow @Nullable String outcome,
      @InFromFlow @Nullable Integer iterations) {
    ResumeFromEventTest.record(
        flow,
        new ResumeFromEventTest.Recorded(
            EventType.AFTER_TRANSIT, step.stepName(), transition, started, outcome, iterations));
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
  @State(initialized = true) Integer iterationsSeen = 0;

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
