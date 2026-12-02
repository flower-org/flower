package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.events.StepInfo;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.InOutPrm;
import com.flower.conf.StepInfoPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** AFTER_STEP fires when the Transition is decided, before its delay; BEFORE_STEP fires after the delay. */
public class AfterStepBeforeDelayTest {
  static final long DELAY_MS = 300;

  static final class Recorded {
    final String event;
    final long nanos;

    Recorded(String event, long nanos) {
      this.event = event;
      this.nanos = nanos;
    }
  }

  static final List<Recorded> RECORDED = new ArrayList<>();

  static synchronized void record(String event) {
    RECORDED.add(new Recorded(event, System.nanoTime()));
  }

  @Test
  void afterStepFiresBeforeTransitionDelay() throws Exception {
    synchronized (AfterStepBeforeDelayTest.class) {
      RECORDED.clear();
    }
    Flower flower = new Flower();
    flower.registerFlow(DelayedTransitionsFlow.class);
    flower.registerEventProfile(StepEventsRecorder.class);
    flower.initialize();

    flower.getFlowExec(DelayedTransitionsFlow.class).runFlow(new DelayedTransitionsFlow()).getFuture().get(10, TimeUnit.SECONDS);

    List<Recorded> recorded;
    synchronized (AfterStepBeforeDelayTest.class) {
      recorded = new ArrayList<>(RECORDED);
    }
    assertEquals(
        List.of(
            "BEFORE_STEP first",
            "AFTER_STEP_ITERATION first",
            "AFTER_STEP first",            // step changes: before the delay
            "BEFORE_STEP second",          // after the delay
            "AFTER_STEP_ITERATION second", // same step again: no AFTER_STEP / BEFORE_STEP
            "AFTER_STEP_ITERATION second",
            "AFTER_STEP second",           // terminal: before the delay
            "AFTER_FLOW"),                 // after the delay
        recorded.stream().map(r -> r.event).collect(Collectors.toList()));

    assertImmediate(recorded, 1, 2);
    assertDelayed(recorded, 2, 3);
    assertDelayed(recorded, 4, 5);
    assertImmediate(recorded, 5, 6);
    assertDelayed(recorded, 6, 7);
  }

  static void assertImmediate(List<Recorded> recorded, int from, int to) {
    long ms = TimeUnit.NANOSECONDS.toMillis(recorded.get(to).nanos - recorded.get(from).nanos);
    assertTrue(ms < DELAY_MS / 2, recorded.get(from).event + " -> " + recorded.get(to).event + ": " + ms + " ms");
  }

  static void assertDelayed(List<Recorded> recorded, int from, int to) {
    long ms = TimeUnit.NANOSECONDS.toMillis(recorded.get(to).nanos - recorded.get(from).nanos);
    assertTrue(ms >= DELAY_MS - 10, recorded.get(from).event + " -> " + recorded.get(to).event + ": " + ms + " ms");
  }
}

@FlowType(firstStep = "first")
@EventProfiles({StepEventsRecorder.class})
class DelayedTransitionsFlow {
  static final Duration DELAY = Duration.ofMillis(AfterStepBeforeDelayTest.DELAY_MS);

  @State int secondRuns;

  @SimpleStepFunction
  static Transition first(@StepRef Transition second) {
    return second.setDelay(DELAY);
  }

  @SimpleStepFunction
  static Transition second(
      @InOut InOutPrm<Integer> secondRuns, @StepRef Transition second, @Terminal Transition end) {
    int runs = secondRuns.getInValue() + 1;
    secondRuns.setOutValue(runs);
    return runs < 2 ? second.setDelay(DELAY) : end.setDelay(DELAY);
  }
}

@EventProfileContainer(name = "StepEventsRecorder")
class StepEventsRecorder {
  public StepEventsRecorder() {}

  @EventFunction(
      types = {EventType.BEFORE_STEP, EventType.AFTER_STEP, EventType.AFTER_STEP_ITERATION},
      concurrency = Concurrency.BLOCKING)
  static void stepEvent(@EventInfo EventType eventType, @StepInfo StepInfoPrm stepInfo) {
    AfterStepBeforeDelayTest.record(eventType + " " + stepInfo.stepName());
  }

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.BLOCKING)
  static void afterFlow() {
    AfterStepBeforeDelayTest.record("AFTER_FLOW");
  }
}
