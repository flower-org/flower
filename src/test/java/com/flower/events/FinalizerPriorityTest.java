package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventCall;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.events.FlowInfo;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowInfoPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** FINALIZERs run by finalizerPriority, then EventProfile name, then Event Function name. */
public class FinalizerPriorityTest {
  static final Map<String, List<String>> RAN = new ConcurrentHashMap<>();

  static void ran(FlowInfoPrm flow, String function) {
    RAN.computeIfAbsent(flow.flowId().toString(), id -> Collections.synchronizedList(new ArrayList<>()))
        .add(function);
  }

  @Test
  void finalizersRunByPriorityThenProfileNameThenFunctionName() throws Exception {
    Flower flower = new Flower();
    flower.registerFlow(FP_Flow.class);
    flower.registerEventProfile(FP_ProfileB.class);
    flower.registerEventProfile(FP_ProfileA.class);
    flower.registerGlobalFunctions(FP_GlobalFunctions.class);
    flower.initialize();

    FlowFuture<FP_Flow> future = flower.getFlowExec(FP_Flow.class).runFlow(new FP_Flow());
    future.getFuture().get(10, TimeUnit.SECONDS);

    assertEquals(
        List.of("B.e", "B.a", "A.g", "B.d", "A.call", "A.h", "A.j", "B.i", "B.f"),
        new ArrayList<>(RAN.get(future.getFlowId().toString())));
  }

  static IllegalStateException initializeFails(Class<?> flowType, Class<?> profileType) {
    Flower flower = new Flower();
    flower.registerFlow(flowType);
    flower.registerEventProfile(profileType);
    flower.registerGlobalFunctions(FP_GlobalFunctions.class);
    return assertThrows(IllegalStateException.class, flower::initialize);
  }

  @Test
  void finalizerPriorityOnOtherConcurrenciesIsRejected() {
    IllegalStateException e = initializeFails(FP_SynchronizedPriorityFlow.class, FP_SynchronizedPriorityProfile.class);
    assertTrue(e.getMessage().contains("only applies to [FINALIZER], not [SYNCHRONIZED]"), e.getMessage());

    e = initializeFails(FP_CallPriorityFlow.class, FP_CallPriorityProfile.class);
    assertTrue(e.getMessage().contains("only applies to [FINALIZER], not [BLOCKING]"), e.getMessage());
  }
}

@FlowType(firstStep = "step")
@EventProfiles({FP_ProfileA.class, FP_ProfileB.class})
class FP_Flow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@GlobalFunctionContainer
class FP_GlobalFunctions {
  @GlobalFunction
  static void recordCall(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "A.call");
  }
}

@EventProfileContainer(name = "A")
class FP_ProfileA {
  public FP_ProfileA() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = 5)
  static void j(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "A.j");
  }

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = 5)
  static void h(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "A.h");
  }

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER)
  static void g(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "A.g");
  }

  @EventCall(
      globalFunctionContainer = FP_GlobalFunctions.class,
      globalFunctionName = "recordCall",
      types = EventType.BEFORE_FLOW,
      concurrency = Concurrency.FINALIZER,
      finalizerPriority = 3)
  static void call(@FlowInfo FlowInfoPrm flow) {}
}

@EventProfileContainer(name = "B")
class FP_ProfileB {
  public FP_ProfileB() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = EventFunction.LAST)
  static void f(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "B.f");
  }

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = 5)
  static void i(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "B.i");
  }

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = -5)
  static void a(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "B.a");
  }

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = EventFunction.FIRST)
  static void e(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "B.e");
  }

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER, finalizerPriority = EventFunction.DEFAULT)
  static void d(@FlowInfo FlowInfoPrm flow) {
    FinalizerPriorityTest.ran(flow, "B.d");
  }
}

@FlowType(firstStep = "step")
@EventProfiles({FP_SynchronizedPriorityProfile.class})
class FP_SynchronizedPriorityFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FP_SynchronizedPriorityProfile")
class FP_SynchronizedPriorityProfile {
  public FP_SynchronizedPriorityProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.SYNCHRONIZED, finalizerPriority = 2)
  static void synchronizedWithPriority() {}
}

@FlowType(firstStep = "step")
@EventProfiles({FP_CallPriorityProfile.class})
class FP_CallPriorityFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FP_CallPriorityProfile")
class FP_CallPriorityProfile {
  public FP_CallPriorityProfile() {}

  @EventCall(
      globalFunctionContainer = FP_GlobalFunctions.class,
      globalFunctionName = "recordCall",
      types = EventType.BEFORE_FLOW,
      concurrency = Concurrency.BLOCKING,
      finalizerPriority = 2)
  static void call(@FlowInfo FlowInfoPrm flow) {}
}
