package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.events.StepInfo;
import com.flower.anno.params.events.TransitionInfo;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.InOutPrm;
import com.flower.conf.StepInfoPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.flower.utilities.FlowerException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

public class TransitionInfoTest {
  static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());

  static void record(EventType event, StepInfoPrm step, Transition transition) {
    SEEN.add(
        String.format(
            "%s %s -> %s terminal=%s delay=%s",
            event, step.stepName(), transition.stepName(), transition.isTerminal(), transition.delay()));
  }

  @Test
  void transitionIsPassedAfterTransitAfterStepIterationAndAfterStep() throws Exception {
    SEEN.clear();
    Flower flower = new Flower();
    flower.registerFlow(TI_Flow.class);
    flower.registerEventProfile(TI_Profile.class);
    flower.initialize();

    flower.getFlowExec(TI_Flow.class).runFlow(new TI_Flow()).getFuture().get();

    assertEquals(
        List.of(
            // first -> second: leaves the Step, so AFTER_STEP fires
            "AFTER_TRANSIT first -> second terminal=false delay=null",
            "AFTER_STEP_ITERATION first -> second terminal=false delay=null",
            "AFTER_STEP first -> second terminal=false delay=null",
            // second -> second: same Step, no AFTER_STEP
            "AFTER_TRANSIT second -> second terminal=false delay=PT0.001S",
            "AFTER_STEP_ITERATION second -> second terminal=false delay=PT0.001S",
            // second -> terminal
            "AFTER_TRANSIT second -> null terminal=true delay=PT0.002S",
            "AFTER_STEP_ITERATION second -> null terminal=true delay=PT0.002S",
            "AFTER_STEP second -> null terminal=true delay=PT0.002S"),
        SEEN);
  }

  @Test
  void nullTransitionFailsTheFlowBeforeAfterTransit() {
    SEEN.clear();
    Flower flower = new Flower();
    flower.registerFlow(TI_NullFlow.class);
    flower.registerEventProfile(TI_Profile.class);
    flower.initialize();

    ExecutionException e =
        assertThrows(
            ExecutionException.class,
            () -> flower.getFlowExec(TI_NullFlow.class).runFlow(new TI_NullFlow()).getFuture().get());
    assertTrue(e.getCause() instanceof FlowerException, String.valueOf(e.getCause()));
    assertTrue(
        e.getCause().getMessage().contains("Function [first] returned `null` Transition object."),
        e.getCause().getMessage());
    assertEquals(List.of(), SEEN);
  }
}

@FlowType(firstStep = "first")
@EventProfiles({TI_Profile.class})
class TI_Flow {
  @State int iterations;

  @SimpleStepFunction
  static Transition first(@StepRef Transition second) {
    return second;
  }

  @SimpleStepFunction
  static Transition second(
      @InOut InOutPrm<Integer> iterations, @StepRef Transition second, @Terminal Transition end) {
    int done = iterations.getInValue() + 1;
    iterations.setOutValue(done);
    return done < 2 ? second.setDelay(Duration.ofMillis(1)) : end.setDelay(Duration.ofMillis(2));
  }
}

@FlowType(firstStep = "first")
@EventProfiles({TI_Profile.class})
class TI_NullFlow {
  @SimpleStepFunction
  static Transition first() {
    return null;
  }
}

@EventProfileContainer(name = "TI_Profile")
class TI_Profile {
  public TI_Profile() {}

  @EventFunction(
      types = {EventType.AFTER_TRANSIT, EventType.AFTER_STEP_ITERATION, EventType.AFTER_STEP},
      concurrency = Concurrency.FINALIZER)
  static void record(
      @EventInfo EventType event, @StepInfo StepInfoPrm step, @TransitionInfo Transition transition) {
    TransitionInfoTest.record(event, step, transition);
  }
}
