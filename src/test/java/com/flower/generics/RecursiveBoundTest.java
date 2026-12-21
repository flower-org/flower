package com.flower.generics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepCall;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Global Functions with recursive (F-bounded) type variables, e.g. {@code <T extends Comparable<T>>}. */
public class RecursiveBoundTest {
  static <T> T runFlow(Class<T> flowType, T flow) throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(RB_Globals.class);
      flower.registerFlow(flowType);
      flower.initialize();
      return flower.getFlowExec(flowType).runFlow(flow).getFuture().get(10, TimeUnit.SECONDS);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void materializedTypeSatisfyingRecursiveBound_accepted() throws Exception {
    assertEquals("a", runFlow(RB_StringFlow.class, new RB_StringFlow()).value);
    assertEquals(1, runFlow(RB_IntegerFlow.class, new RB_IntegerFlow()).value);
  }

  @Test
  void typeNotSatisfyingRecursiveBound_rejected() {
    // RB_Foo is a Comparable<String>, not a Comparable<RB_Foo>: T, assigned RB_Foo, can't be String in its bound
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> runFlow(RB_FooFlow.class, new RB_FooFlow()));
    assertTrue(e.getMessage().contains("parameter type mismatch"), e.getMessage());
  }

  @Test
  void flowFieldWithRecursiveBound_accepted() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(RB_BaseFlow.class, RB_StringChildFlow.class);
      flower.initialize();
      RB_StringChildFlow flow =
          flower
              .getFlowExec(RB_StringChildFlow.class)
              .runFlow(new RB_StringChildFlow())
              .getFuture()
              .get(10, TimeUnit.SECONDS);
      assertEquals("s", flow.value);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  @Timeout(10)
  void expandingRecursiveBound_rejectedPromptly() {
    // T <- Expanding<String> needs Expanding<String> to be a Comparable<T>, but it's a Comparable<Expanding<List<String>>>:
    // T can't be rebound while its bounds are checked, instead of expanding forever
    assertThrows(IllegalStateException.class, () -> runFlow(RB_ExpandingFlow.class, new RB_ExpandingFlow()));
  }

  /** Runs {@code child}, a concrete Flow registered with its {@code base}. */
  static <T> T runChild(Class<?> base, Class<T> childType, T child) throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(RB_Globals.class);
      flower.registerFlow(base, childType);
      flower.initialize();
      return flower.getFlowExec(childType).runFlow(child).getFuture().get(10, TimeUnit.SECONDS);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void inheritedTypeVariable_resolvedByChild_toGlobalTransit_accepted() throws Exception {
    // In RB_TransitChild, the FlowSuperType's C (bounded by Comparable<String>) is String, which fits T extends
    // Comparable<T>
    assertEquals("t", runChild(RB_ComparableBase.class, RB_TransitChild.class, new RB_TransitChild()).value);
  }

  @Test
  void inheritedTypeVariable_resolvedByChild_toGlobalCall_accepted() throws Exception {
    assertEquals("c", runChild(RB_ComparableBase.class, RB_CallChild.class, new RB_CallChild()).value);
  }

  @Test
  void mutuallyRecursiveBounds_accepted() throws Exception {
    assertEquals("a", runFlow(RB_MutualFlow.class, new RB_MutualFlow()).value);
  }

  @Test
  void callTypeVariableWithRecursiveBound_accepted() throws Exception {
    assertEquals("g", runFlow(RB_GenericFlow.class, new RB_GenericFlow<>("g")).value);
  }
}

@GlobalFunctionContainer
class RB_Globals {
  @GlobalFunction
  static <T extends Comparable<T>> Transition compare(@In T value, @Terminal Transition end) {
    return end;
  }

  @GlobalFunction
  static <T extends Comparable<T>> Transition transitCompare(@In T value, @Terminal Transition end) {
    return end;
  }

  @GlobalFunction
  static <T extends Comparable<U>, U extends Comparable<T>> Transition mutual(
      @In T value, @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("ComparableType") // Deliberately not a Comparable<RB_Foo>
class RB_Foo implements Comparable<String> {
  @Override
  public int compareTo(String o) {
    return 0;
  }
}

@FlowType(firstStep = "step")
class RB_StringFlow {
  @State final String value = "a";

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "compare")
  static Transition step(@In String value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "step")
class RB_IntegerFlow {
  @State final Integer value = 1;

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "compare")
  static Transition step(@In Integer value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "step")
class RB_FooFlow {
  @State final RB_Foo value = new RB_Foo();

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "compare")
  static Transition step(@In RB_Foo value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "step")
class RB_MutualFlow {
  @State final String value = "a";

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "mutual")
  static Transition step(@In String value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "step")
class RB_GenericFlow<C extends Comparable<C>> {
  @State final C value;

  RB_GenericFlow(C value) {
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "compare")
  static <C extends Comparable<C>> Transition step(@In C value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "step")
abstract class RB_BaseFlow<C extends Comparable<C>> {
  @State(init = Init.INITIALIZED) C value;

  @SimpleStepFunction
  static <C extends Comparable<C>> Transition step(@In C value, @In(from = "value") Comparable<C> comparable, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = RB_BaseFlow.class)
class RB_StringChildFlow extends RB_BaseFlow<String> {
  RB_StringChildFlow() {
    value = "s";
  }
}

@SuppressWarnings("ComparableType") // Deliberately not a Comparable<RB_Expanding<X>>
class RB_Expanding<X> implements Comparable<RB_Expanding<List<X>>> {
  @Override
  public int compareTo(RB_Expanding<List<X>> other) {
    return 0;
  }
}

@FlowType(firstStep = "step")
class RB_ExpandingFlow {
  @State final RB_Expanding<String> value = new RB_Expanding<>();

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "compare")
  static Transition step(@In RB_Expanding<String> value, @Terminal Transition end) {
    return null;
  }
}

/** Its ordinary step is overridden by the children, which call Global Functions. */
@FlowType(firstStep = "step")
abstract class RB_ComparableBase<C extends Comparable<String>> {
  @State final C value;

  RB_ComparableBase(C value) {
    this.value = value;
  }

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

/** Reads the FlowSuperType's C field, String here, in a global transit requiring T extends Comparable<T>. */
@FlowType(extendz = RB_ComparableBase.class)
class RB_TransitChild extends RB_ComparableBase<String> {
  RB_TransitChild() {
    super("t");
  }

  @StepFunction(globalTransitContainer = RB_Globals.class, globalTransit = "transitCompare")
  static void step() {}
}

/** Passes the FlowSuperType's C field, String here, to a Global Function requiring T extends Comparable<T>. */
@FlowType(extendz = RB_ComparableBase.class)
class RB_CallChild extends RB_ComparableBase<String> {
  RB_CallChild() {
    super("c");
  }

  @SimpleStepCall(globalFunctionContainer = RB_Globals.class, globalFunctionName = "compare")
  static Transition step(@In String value, @Terminal Transition end) {
    return null;
  }
}
