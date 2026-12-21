package com.flower.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.flow.FlowType;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowSchedulingException;
import com.flower.conf.Transition;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Rejections by the engine's scheduler fail the Flow with {@link FlowSchedulingException}; a {@link
 * RejectedExecutionException} thrown by the Flow's own code doesn't become one.
 */
public class FlowSchedulingExceptionTest {
  /** Refuses delayed tasks, as a scheduler might while shutting down. */
  static class RefusingDelays extends ScheduledThreadPoolExecutor {
    RefusingDelays() {
      super(1);
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
      if (delay > 0) {
        throw new RejectedExecutionException("no delayed tasks");
      }
      return super.schedule(command, delay, unit);
    }

    @Override
    public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
      if (delay > 0) {
        throw new RejectedExecutionException("no delayed tasks");
      }
      return super.schedule(callable, delay, unit);
    }
  }

  static Throwable failure(FlowFuture<?> future) {
    ExecutionException e =
        assertThrows(ExecutionException.class, () -> future.getFuture().get(10, TimeUnit.SECONDS));
    return e.getCause();
  }

  @Test
  void aRefusedDelayedTransitionFailsTheFlowWithFlowSchedulingException() {
    Flower flower = new Flower(new RefusingDelays());
    try {
      flower.registerFlow(FSE_DelayedFlow.class, FSE_RejectingFlow.class);
      flower.initialize();
      Throwable error = failure(flower.getFlowExec(FSE_DelayedFlow.class).runFlow(new FSE_DelayedFlow()));
      assertTrue(FlowSchedulingException.isCause(error), String.valueOf(error));
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void aStoppedSchedulerFailsTheFlowWithFlowSchedulingException() {
    Flower flower = new Flower();
    flower.registerFlow(FSE_DelayedFlow.class, FSE_RejectingFlow.class);
    flower.initialize();
    flower.shutdownScheduler();
    Throwable error;
    try {
      error = failure(flower.getFlowExec(FSE_DelayedFlow.class).runFlow(new FSE_DelayedFlow()));
    } catch (FlowSchedulingException thrown) {
      error = thrown;
    }
    assertTrue(FlowSchedulingException.isCause(error), String.valueOf(error));
  }

  @Test
  void theFlowsOwnRejectedExecutionExceptionIsntOne() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(FSE_DelayedFlow.class, FSE_RejectingFlow.class);
      flower.initialize();
      Throwable error = failure(flower.getFlowExec(FSE_RejectingFlow.class).runFlow(new FSE_RejectingFlow()));
      assertFalse(FlowSchedulingException.isCause(error), String.valueOf(error));
      assertEquals("the Flow's own", error.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void isCauseLooksThroughCauses() {
    FlowSchedulingException scheduling = new FlowSchedulingException("refused", null);
    assertTrue(FlowSchedulingException.isCause(new IllegalStateException(new RuntimeException(scheduling))));
    assertFalse(FlowSchedulingException.isCause(new RejectedExecutionException("plain")));
    assertFalse(FlowSchedulingException.isCause(null));
    RuntimeException outer = new RuntimeException("outer");
    outer.addSuppressed(scheduling);
    assertTrue(FlowSchedulingException.isCause(outer));
  }

  /** Two exceptions causing each other: checked once each, no endless loop (which fails, not hangs, the build). */
  @Test
  @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void isCauseHandlesCyclicCauses() {
    RuntimeException first = new RuntimeException("first");
    RuntimeException second = new RuntimeException("second", first);
    first.initCause(second);
    assertFalse(FlowSchedulingException.isCause(first));
  }
}

@FlowType(name = "FSE_Delayed", firstStep = "first")
class FSE_DelayedFlow {
  @SimpleStepFunction
  static Transition first(@StepRef Transition second) {
    return second.setDelay(Duration.ofMillis(50));
  }

  @SimpleStepFunction
  static Transition second(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "FSE_Rejecting", firstStep = "only")
class FSE_RejectingFlow {
  @SimpleStepFunction
  static Transition only(@Terminal Transition end) {
    throw new RejectedExecutionException("the Flow's own");
  }
}
