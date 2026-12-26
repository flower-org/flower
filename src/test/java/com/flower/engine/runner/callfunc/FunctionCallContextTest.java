package com.flower.engine.runner.callfunc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import org.junit.jupiter.api.Test;

class FunctionCallContextTest {
  /** Asked for on every function call, so it isn't built each time. */
  @Test
  void theFlowStepInfoIsBuiltOnce() throws Exception {
    FunctionCallContext context =
        new FunctionCallContext(List.of(), String.class.getMethod("length"), "length");
    assertEquals("{ Class: java.lang.String; Method: length }", context.getFlowStepInfo());
    assertSame(context.getFlowStepInfo(), context.getFlowStepInfo());
  }
}
