package com.flower.events;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowExec;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FlowInheritanceForEventFunctionProfilesTest {
  static final List<String> FIRED = new CopyOnWriteArrayList<>();

  @Test
  public void childFlowRunsOnlyItsOwnEventProfiles() throws ExecutionException, InterruptedException {
    FIRED.clear();
    Flower flower = new Flower();
    try {
      flower.registerFlow(E3_TestFlow1.class);
      flower.registerFlow(E3_TestChildFlow1_1.class);
      flower.registerEventProfile(E3_TestEventProfile1.class);
      flower.registerEventProfile(E3_TestEventProfile2.class);

      flower.initialize();

      // EventProfiles aren't inherited: the child has only its own
      assertEquals(Set.of(E3_TestEventProfile1.class), flower.getEventProfiles(E3_TestFlow1.class));
      assertEquals(Set.of(E3_TestEventProfile2.class), flower.getEventProfiles(E3_TestChildFlow1_1.class));

      FlowExec<E3_TestChildFlow1_1> flowExec = flower.getFlowExec(E3_TestChildFlow1_1.class);
      flowExec.runFlow(new E3_TestChildFlow1_1()).getFuture().get();

      assertTrue(FIRED.contains("Profile2 " + EventType.BEFORE_FLOW), FIRED.toString());
      assertTrue(FIRED.contains("Profile2 " + EventType.AFTER_FLOW), FIRED.toString());
      assertTrue(FIRED.stream().noneMatch(event -> event.startsWith("Profile1 ")), FIRED.toString());
    } finally {
      flower.shutdownScheduler();
    }
  }
}

@FlowType(name = "ParentFlow", firstStep = "transit")
@EventProfiles({E3_TestEventProfile1.class})
class E3_TestFlow1 {
  @SimpleStepFunction
  static Transition transit(@Terminal Transition end) {
    System.out.println("step");
    return end;
  }
}

@FlowType(extendz = E3_TestFlow1.class, firstStep = "transit")
@EventProfiles({E3_TestEventProfile2.class})
class E3_TestChildFlow1_1 extends E3_TestFlow1 {}

@EventProfileContainer(name = "TestEventProfile1")
class E3_TestEventProfile1 {
  public E3_TestEventProfile1() {}

  @EventFunction(
      concurrency = Concurrency.BLOCKING, // AFTER_FLOW must be recorded before the Flow future completes
      types = {
        EventType.BEFORE_FLOW,
        EventType.AFTER_FLOW,
        EventType.BEFORE_STEP,
        EventType.AFTER_STEP,
        EventType.BEFORE_STEP_ITERATION,
        EventType.AFTER_STEP_ITERATION,
        EventType.BEFORE_EXEC,
        EventType.AFTER_EXEC,
        EventType.BEFORE_TRANSIT,
        EventType.AFTER_TRANSIT,
        EventType.FLOW_EXCEPTION
      })
  static void event(@EventInfo EventType event) {
    FlowInheritanceForEventFunctionProfilesTest.FIRED.add("Profile1 " + event);
  }
}

@EventProfileContainer(name = "TestEventProfile2")
class E3_TestEventProfile2 {
  public E3_TestEventProfile2() {}

  @EventFunction(
      concurrency = Concurrency.BLOCKING, // AFTER_FLOW must be recorded before the Flow future completes
      types = {
        EventType.BEFORE_FLOW,
        EventType.AFTER_FLOW,
        EventType.BEFORE_STEP,
        EventType.AFTER_STEP,
        EventType.BEFORE_STEP_ITERATION,
        EventType.AFTER_STEP_ITERATION,
        EventType.BEFORE_EXEC,
        EventType.AFTER_EXEC,
        EventType.BEFORE_TRANSIT,
        EventType.AFTER_TRANSIT,
        EventType.FLOW_EXCEPTION
      })
  static void event(@EventInfo EventType event) {
    FlowInheritanceForEventFunctionProfilesTest.FIRED.add("Profile2 " + event);
  }
}
