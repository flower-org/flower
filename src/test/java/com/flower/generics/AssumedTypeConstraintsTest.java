package com.flower.generics;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.flow.State;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepCall;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.InRet;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.google.common.collect.ImmutableList;
import java.util.List;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Every type a Global Function's type variable assumes within one parameter must agree with the others, not
 * just the last one: e.g. T = String (Inner's argument) and T = Integer (Outer's) for {@code
 * Outer<Integer>.Inner<String>} into {@code Outer<T>.Inner<T>}.
 */
class AssumedTypeConstraintsTest {
  static void assertConflict(Class<?> flowType) {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(AT_GlobalFunctions.class);
      flower.registerFlow(flowType);
      IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
      assertTrue(e.getMessage().contains("Global function parameter assumes conflicting types"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  static <F> F run(Class flowType, F flow) throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerGlobalFunctions(AT_GlobalFunctions.class);
      flower.registerFlow(flowType);
      flower.initialize();
      return (F) flower.getFlowExec(flowType).runFlow(flow).getFuture().get();
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void ownerAndMemberArgumentsConflict() {
    assertConflict(AT_OwnerConflictFlow.class);
  }

  @Test
  void ownerAndMemberArgumentsAgree() throws Exception {
    AT_OwnerFlow flow = new AT_OwnerFlow(new AT_Outer<Integer>().new Inner<Integer>(), 1);
    assertSame(flow.box, run(AT_OwnerFlow.class, flow).box);
  }

  @Test
  void argumentsOfOneParameterConflict() {
    // T = String, then T = Integer, as the other parameter: only the last assumption agreed with it
    assertConflict(AT_PairConflictFlow.class);
  }

  @Test
  void argumentsOfOneParameterAgree() throws Exception {
    AT_PairFlow flow = new AT_PairFlow(new AT_Pair<>(), 1);
    assertSame(flow.pair, run(AT_PairFlow.class, flow).pair);
  }

  @Test
  void compoundAssumptionsAreComparedInTheFlowsScope() throws Exception {
    // T = List<Flow's X> from the field, and List<STEP's X> from STEP's return value: the same type in the Flow
    List<String> values = ImmutableList.of("a");
    AT_TransitFlow<String> flow = new AT_TransitFlow<>(new AT_Pair<>(), values);
    assertSame(values, run(AT_TransitFlow.class, flow).values);
  }

  @Test
  void unrelatedMethodVariablesKeepTheirIdentity() {
    // A = List<factory's T> (through Source) and A = List<the Flow's T>: same name, different declarations
    assertConflict(localFlowCapturingAMethodVariable());
  }

  /** {@code T extends Number} here, and {@code T extends CharSequence} in the Flow. */
  static <T extends Number> Class<?> localFlowCapturingAMethodVariable() {
    class Source<U> implements AT_Two<List<T>, U> {}

    @FlowType(firstStep = "STEP")
    class LocalFlow<T extends CharSequence> {
      @State @Nullable Source<String> source;
      @State @Nullable List<T> value;

      @StepFunction(globalTransitContainer = AT_GlobalFunctions.class, globalTransit = "TWO")
      static void STEP() {}
    }

    return LocalFlow.class;
  }

  @Test
  void outputArgumentsConflict() {
    assertConflict(AT_OutConflictFlow.class);
  }

  @Test
  void outputArgumentsAgree() throws Exception {
    assertTrue(run(AT_OutFlow.class, new AT_OutFlow(1)).pair != null);
  }
}

class AT_Outer<O> {
  class Inner<I> {}
}

class AT_Pair<A, B> {}

interface AT_Two<A, B> {}

@GlobalFunctionContainer
class AT_GlobalFunctions {
  @GlobalFunction
  static <T> Transition OWNER(@In AT_Outer<T>.Inner<T> box, @In T value, @Terminal Transition end) {
    return end;
  }

  @GlobalFunction
  static <T> Transition PAIR(@In AT_Pair<T, T> pair, @In T value, @Terminal Transition end) {
    return end;
  }

  @GlobalFunction
  static <T, U> Transition FINISH(@In AT_Pair<T, U> pair, @InRet T result, @Terminal Transition end) {
    return end;
  }

  @GlobalFunction
  static <A, B> Transition TWO(
      @In @Nullable AT_Two<A, B> source, @In @Nullable A value, @Terminal Transition end) {
    return end;
  }

  @GlobalFunction
  static <T> Transition OUT(@In T value, @Out OutPrm<AT_Pair<T, T>> pair, @Terminal Transition end) {
    pair.setOutValue(new AT_Pair<>());
    return end;
  }
}

@FlowType(firstStep = "STEP")
class AT_OwnerConflictFlow {
  @State final AT_Outer<Integer>.Inner<String> box;
  @State final Integer value;

  AT_OwnerConflictFlow(AT_Outer<Integer>.Inner<String> box, Integer value) {
    this.box = box;
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = AT_GlobalFunctions.class, globalFunctionName = "OWNER")
  static Transition STEP(
      @In AT_Outer<Integer>.Inner<String> box, @In Integer value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "STEP")
class AT_OwnerFlow {
  @State final AT_Outer<Integer>.Inner<Integer> box;
  @State final Integer value;

  AT_OwnerFlow(AT_Outer<Integer>.Inner<Integer> box, Integer value) {
    this.box = box;
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = AT_GlobalFunctions.class, globalFunctionName = "OWNER")
  static Transition STEP(
      @In AT_Outer<Integer>.Inner<Integer> box, @In Integer value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "STEP")
class AT_PairConflictFlow {
  @State final AT_Pair<String, Integer> pair;
  @State final Integer value;

  AT_PairConflictFlow(AT_Pair<String, Integer> pair, Integer value) {
    this.pair = pair;
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = AT_GlobalFunctions.class, globalFunctionName = "PAIR")
  static Transition STEP(
      @In AT_Pair<String, Integer> pair, @In Integer value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "STEP")
class AT_PairFlow {
  @State final AT_Pair<Integer, Integer> pair;
  @State final Integer value;

  AT_PairFlow(AT_Pair<Integer, Integer> pair, Integer value) {
    this.pair = pair;
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = AT_GlobalFunctions.class, globalFunctionName = "PAIR")
  static Transition STEP(
      @In AT_Pair<Integer, Integer> pair, @In Integer value, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "STEP")
class AT_OutConflictFlow {
  @State final Integer value;
  @State @Nullable AT_Pair<String, Integer> pair;

  AT_OutConflictFlow(Integer value) {
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = AT_GlobalFunctions.class, globalFunctionName = "OUT")
  static Transition STEP(
      @In Integer value, @Out OutPrm<AT_Pair<String, Integer>> pair, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "STEP")
class AT_OutFlow {
  @State final Integer value;
  @State @Nullable AT_Pair<Integer, Integer> pair;

  AT_OutFlow(Integer value) {
    this.value = value;
  }

  @SimpleStepCall(globalFunctionContainer = AT_GlobalFunctions.class, globalFunctionName = "OUT")
  static Transition STEP(
      @In Integer value, @Out OutPrm<AT_Pair<Integer, Integer>> pair, @Terminal Transition end) {
    return null;
  }
}

@FlowType(firstStep = "STEP")
class AT_TransitFlow<X> {
  @State final AT_Pair<List<X>, Integer> pair;
  @State final List<X> values;

  AT_TransitFlow(AT_Pair<List<X>, Integer> pair, List<X> values) {
    this.pair = pair;
    this.values = values;
  }

  @StepFunction(globalTransitContainer = AT_GlobalFunctions.class, globalTransit = "FINISH")
  static <X> List<X> STEP(@In List<X> values) {
    return values;
  }
}
