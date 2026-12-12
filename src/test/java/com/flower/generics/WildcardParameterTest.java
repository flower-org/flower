package com.flower.generics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Wildcard Function parameters fed from generic Flow fields. */
public class WildcardParameterTest {
  @Test
  void flowTypeVariable_toLowerBoundedWildcard_rejected() {
    // T may be Integer, so a List<T> isn't a List<? super String>
    Flower flower = new Flower();
    try {
      flower.registerFlow(WP_SuperStringFlow.class);
      IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
      assertTrue(e.getMessage().contains("parameter type mismatch"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void flowTypeVariable_toUnboundedWildcard_accepted() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(WP_AnyFlow.class);
      flower.initialize();
      WP_AnyFlow<Integer> flow =
          flower
              .getFlowExec(WP_AnyFlow.class)
              .runFlow(new WP_AnyFlow<>(List.of(1, 2)))
              .getFuture()
              .get(10, TimeUnit.SECONDS);
      assertEquals(2, flow.items.size());
    } finally {
      flower.shutdownScheduler();
    }
  }
}

@FlowType(firstStep = "step")
class WP_SuperStringFlow<T> {
  @State final List<T> items;

  WP_SuperStringFlow(List<T> items) {
    this.items = items;
  }

  @SimpleStepFunction
  static Transition step(@In List<? super String> items, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
class WP_AnyFlow<T> {
  @State final List<T> items;

  WP_AnyFlow(List<T> items) {
    this.items = items;
  }

  @SimpleStepFunction
  static Transition step(@In List<?> items, @Terminal Transition end) {
    return end;
  }
}
