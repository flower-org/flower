package com.flower.flows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/** A generic Flow with a field of its own type: its type variable must match itself. */
public class SelfReferentialGenericFlowTest {
  @Test
  void fieldOfTheFlowsOwnGenericType() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(SR_BoxFlow.class, SR_StringBoxFlow.class);
      flower.initialize();

      SR_StringBoxFlow outer = new SR_StringBoxFlow();
      outer.parent = new SR_StringBoxFlow();
      assertEquals("has parent", flower.getFlowExec(SR_StringBoxFlow.class).runFlow(outer).getFuture().get().result);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void innerClassArgumentIsNotResolvedThroughItsOwner() {
    // SR_OuterFlow<String>.Inner<T> is an SR_Two<String, T>, with T = Integer in SR_IntegerOuterFlow
    Flower flower = new Flower();
    try {
      assertThrows(
          Exception.class,
          () -> {
            flower.registerFlow(SR_OuterFlow.class, SR_IntegerOuterFlow.class);
            flower.initialize();
          });
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void outputToAnInheritedFieldOfAnArrayType() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(SR_ArrayBaseFlow.class, SR_ArrayMidFlow.class, SR_StringArrayFlow.class);
      flower.initialize();

      String[] value = flower.getFlowExec(SR_StringArrayFlow.class).runFlow(new SR_StringArrayFlow()).getFuture().get().value;
      assertEquals("a", value[0]);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void fieldOfAGenericSubclassOfTheFlow() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(SR_SubBoxFlow.class, SR_StringSubBoxFlow.class);
      flower.initialize();

      SR_StringSubBoxFlow outer = new SR_StringSubBoxFlow();
      outer.sub = new SR_SubBox<>();
      assertEquals("has sub", flower.getFlowExec(SR_StringSubBoxFlow.class).runFlow(outer).getFuture().get().result);
    } finally {
      flower.shutdownScheduler();
    }
  }
}

@FlowType(firstStep = "step")
class SR_BoxFlow<T> {
  @State @Nullable SR_BoxFlow<T> parent;
  @State @Nullable String result;

  @SimpleStepFunction
  static <T> Transition step(
      @In @Nullable SR_BoxFlow<T> parent, @Out OutPrm<String> result, @Terminal Transition end) {
    result.setOutValue(parent == null ? "no parent" : "has parent");
    return end;
  }
}

@FlowType(extendz = SR_BoxFlow.class)
class SR_StringBoxFlow extends SR_BoxFlow<String> {}

/** SR_SubBox<X> -> SR_SubBoxFlow<X>: X is mapped to the Flow's T, and T is the argument in SR_SubBox<T>. */
class SR_SubBox<X> extends SR_SubBoxFlow<X> {}

@FlowType(firstStep = "step")
class SR_SubBoxFlow<T> {
  @State @Nullable SR_SubBox<T> sub;
  @State @Nullable String result;

  @SimpleStepFunction
  static <T> Transition step(
      @In(from = "sub") @Nullable SR_SubBoxFlow<T> box, @Out OutPrm<String> result, @Terminal Transition end) {
    result.setOutValue(box == null ? "no sub" : "has sub");
    return end;
  }
}

@FlowType(extendz = SR_SubBoxFlow.class)
class SR_StringSubBoxFlow extends SR_SubBoxFlow<String> {}

class SR_Two<A, B> {}

@FlowType(firstStep = "step")
class SR_OuterFlow<T> {
  class Inner<U> extends SR_Two<T, U> {}

  @State @Nullable SR_OuterFlow<String>.Inner<T> value;

  @SimpleStepFunction
  static Transition step(@In(from = "value") @Nullable SR_Two<String, String> two, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = SR_OuterFlow.class)
class SR_IntegerOuterFlow extends SR_OuterFlow<Integer> {}

@FlowType(firstStep = "fill")
class SR_ArrayBaseFlow<T> {
  @State @Nullable T value;

  @SimpleStepFunction
  static Transition fill(@Terminal Transition end) {
    throw new UnsupportedOperationException("Overridden by SR_StringArrayFlow");
  }
}

@FlowType(extendz = SR_ArrayBaseFlow.class)
class SR_ArrayMidFlow<U> extends SR_ArrayBaseFlow<U[]> {}

/** SR_ArrayBaseFlow's T is String[] here: through SR_ArrayMidFlow<String>'s U[]. */
@FlowType(extendz = SR_ArrayMidFlow.class, firstStep = "fill")
class SR_StringArrayFlow extends SR_ArrayMidFlow<String> {
  @SimpleStepFunction
  static Transition fill(@Out OutPrm<String[]> value, @Terminal Transition end) {
    value.setOutValue(new String[] {"a"});
    return end;
  }
}
