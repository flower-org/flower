package com.flower.generics;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Function type variables whose bounds equal their Flow's, with wildcards and generic arrays. */
public class BoundMatchTest {
  static void initialize(Class<?> flowType) {
    Flower flower = new Flower();
    try {
      flower.registerFlow(flowType);
      flower.initialize();
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void wildcardBoundMentioningTypeVariable_matches() {
    initialize(BM_WildcardFlow.class);
  }

  @Test
  void genericArrayBound_matches() {
    initialize(BM_ArrayFlow.class);
  }

  @Test
  void ownerTypeArguments_compared() {
    initialize(BM_OwnerFlow.class);
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> initialize(BM_OtherOwnerFlow.class));
    assertTrue(e.getMessage().contains("bounds must equal"), e.getMessage());
  }
}

class BM_Outer<X> {
  class Inner<Y> {}
}

@FlowType(firstStep = "step")
class BM_WildcardFlow<C extends Supplier<? extends C>> {
  @State final C value;

  BM_WildcardFlow(C value) {
    this.value = value;
  }

  @SimpleStepFunction
  static <C extends Supplier<? extends C>> Transition step(@In C value, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
class BM_ArrayFlow<C extends Comparable<C[]>> {
  @State final C value;

  BM_ArrayFlow(C value) {
    this.value = value;
  }

  @SimpleStepFunction
  static <C extends Comparable<C[]>> Transition step(@In C value, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
class BM_OwnerFlow<A, B extends BM_Outer<A>.Inner<B>> {
  @State final B value;

  BM_OwnerFlow(B value) {
    this.value = value;
  }

  @SimpleStepFunction
  static <A, B extends BM_Outer<A>.Inner<B>> Transition step(@In B value, @Terminal Transition end) {
    return end;
  }
}

/** Its Function's B is bounded by BM_Outer<String>.Inner<B>, not BM_Outer<A>.Inner<B>. */
@FlowType(firstStep = "step")
class BM_OtherOwnerFlow<A, B extends BM_Outer<A>.Inner<B>> {
  @State final B value;

  BM_OtherOwnerFlow(B value) {
    this.value = value;
  }

  @SimpleStepFunction
  static <A, B extends BM_Outer<String>.Inner<B>> Transition step(@Terminal Transition end) {
    return end;
  }
}
