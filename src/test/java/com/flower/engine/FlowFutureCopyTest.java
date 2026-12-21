package com.flower.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.step.FlowFactory;
import com.flower.anno.params.step.FlowRepo;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFactoryPrm;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowId;
import com.flower.conf.FlowRepoPrm;
import com.flower.conf.FlowResume;
import com.flower.conf.InOutPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.utilities.FuturesTool;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * {@link FlowFuture#getFuture()} and {@code @FlowRepo} lookups give copies of the engine's own future: a caller
 * cancelling or completing one doesn't end the Flow, or make it look ended to anyone else.
 */
public class FlowFutureCopyTest {
  static void withFlower(Consumer<Flower> test) {
    Flower flower = new Flower();
    try {
      flower.registerFlow(FFC_DelayedFlow.class, FFC_FailingFlow.class, FFC_ParentFlow.class, FFC_ChildFlow.class);
      flower.initialize();
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void cancellingAStartedFlowsFutureDoesntStopIt() {
    withFlower(flower -> {
      FlowFuture<FFC_DelayedFlow> running = flower.getFlowExec(FFC_DelayedFlow.class).runFlow(new FFC_DelayedFlow());
      assertCancelledCopyDoesntEndIt(flower, running);
    });
  }

  @Test
  void cancellingAResumedFlowsFutureDoesntStopIt() {
    withFlower(flower -> {
      FlowFuture<FFC_DelayedFlow> running = flower.getFlowResumer(FFC_DelayedFlow.class)
          .resume(FlowResume.after(EventType.BEFORE_FLOW, new FFC_DelayedFlow()).build());
      assertCancelledCopyDoesntEndIt(flower, running);
    });
  }

  /** While the Flow waits on its delayed Transition, a cancelled copy changes nothing else. */
  static void assertCancelledCopyDoesntEndIt(Flower flower, FlowFuture<FFC_DelayedFlow> running) {
    CompletableFuture<FFC_DelayedFlow> cancelled = running.getFuture();
    assertNotSame(cancelled, running.getFuture());
    assertTrue(cancelled.cancel(false));
    assertTrue(cancelled.isCancelled());

    CompletableFuture<FFC_DelayedFlow> other = running.getFuture();
    assertFalse(other.isDone());
    // Still active: its FlowId can't be resumed again
    FlowResume<FFC_DelayedFlow> again =
        FlowResume.after(EventType.BEFORE_FLOW, new FFC_DelayedFlow()).flowId(running.getFlowId()).build();
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> flower.getFlowResumer(FFC_DelayedFlow.class).resume(again));
    assertTrue(e.getMessage().contains("already running"), e.getMessage());

    assertEquals("first second", join(other).log);
    assertEquals("first second", join(running.getFuture()).log);
    assertThrows(CancellationException.class, cancelled::join);
  }

  /** Completing a copy doesn't complete the Flow's result for anyone else either. */
  @Test
  void completingACopyDoesntCompleteTheFlow() {
    withFlower(flower -> {
      FlowFuture<FFC_DelayedFlow> running = flower.getFlowExec(FFC_DelayedFlow.class).runFlow(new FFC_DelayedFlow());
      FFC_DelayedFlow fake = new FFC_DelayedFlow();
      assertTrue(running.getFuture().complete(fake));
      FFC_DelayedFlow result = join(running.getFuture());
      assertNotSame(fake, result);
      assertEquals("first second", result.log);
    });
  }

  /** A copy fails with the Flow's own exception, as the engine's future did, not wrapped again. */
  @Test
  void aCopyFailsWithTheFlowsException() {
    withFlower(flower -> {
      CompletableFuture<FFC_FailingFlow> future =
          flower.getFlowExec(FFC_FailingFlow.class).runFlow(new FFC_FailingFlow()).getFuture();
      ExecutionException e = assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
      assertSame(IllegalStateException.class, e.getCause().getClass());
      assertEquals("boom", e.getCause().getMessage());
    });
  }

  /** A @FlowRepo lookup gives a copy too: the parent cancelling it doesn't end its child Flow. */
  @Test
  void cancellingAFlowRepoLookupDoesntStopTheChildFlow() {
    withFlower(flower -> {
      FFC_ParentFlow parent = join(flower.getFlowExec(FFC_ParentFlow.class).runFlow(new FFC_ParentFlow()).getFuture());
      assertEquals("cancelled true, other done false, child first second", parent.log);
    });
  }

  @Test
  void copyOfKeepsValuesAndExceptions() {
    CompletableFuture<String> original = new CompletableFuture<>();
    CompletableFuture<String> copy = FuturesTool.copyOf(original);
    assertTrue(copy.cancel(false));
    assertFalse(original.isDone());
    CompletableFuture<String> second = FuturesTool.copyOf(original);
    original.complete("value");
    assertEquals("value", second.join());

    IllegalStateException boom = new IllegalStateException("boom");
    CompletableFuture<String> failed = FuturesTool.copyOf(CompletableFuture.failedFuture(boom));
    CompletionException e = assertThrows(CompletionException.class, failed::join);
    assertSame(boom, e.getCause());
  }

  static <T> T join(CompletableFuture<T> future) {
    try {
      return future.get(10, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  static <T> T join(FlowFuture<T> future) {
    return join(future.getFuture());
  }
}

/** Waits on a delayed Transition between its two Steps. */
@FlowType(name = "FFC_Delayed", firstStep = "first")
class FFC_DelayedFlow {
  @State String log = "";

  @SimpleStepFunction
  static Transition first(@Out OutPrm<String> log, @StepRef Transition second) {
    log.setOutValue("first");
    return second.setDelay(Duration.ofMillis(300));
  }

  @SimpleStepFunction
  static Transition second(@InOut(throwIfNull = true) InOutPrm<String> log, @Terminal Transition end) {
    log.setOutValue(log.getInValue() + " second");
    return end;
  }
}

@FlowType(name = "FFC_Failing", firstStep = "only")
class FFC_FailingFlow {
  @SimpleStepFunction
  static Transition only(@Terminal Transition end) {
    throw new IllegalStateException("boom");
  }
}

/** Starts a child Flow, cancels its first @FlowRepo lookup, and waits for it through a second one. */
@FlowType(name = "FFC_Parent", firstStep = "start")
class FFC_ParentFlow {
  @State String log = "";
  @State FlowId childFlowId;

  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<FFC_ChildFlow> children,
      @Out OutPrm<FlowId> childFlowId,
      @StepRef Transition await) {
    childFlowId.setOutValue(children.runChildFlow(new FFC_ChildFlow()).getFlowId());
    return await;
  }

  @SimpleStepFunction
  static CompletableFuture<Transition> await(
      @FlowRepo FlowRepoPrm<FFC_ChildFlow> repo,
      @In FlowId childFlowId,
      @Out OutPrm<String> log,
      @Terminal Transition end) {
    CompletableFuture<FFC_ChildFlow> first = repo.getFlowFuture(childFlowId);
    boolean cancelled = first.cancel(false);
    CompletableFuture<FFC_ChildFlow> other = repo.getFlowFuture(childFlowId);
    String before = "cancelled " + cancelled + ", other done " + other.isDone();
    return other.thenApply(child -> {
      log.setOutValue(before + ", child " + child.log);
      return end;
    });
  }
}

@FlowType(name = "FFC_Child", firstStep = "first")
class FFC_ChildFlow {
  @State String log = "";

  @SimpleStepFunction
  static Transition first(@Out OutPrm<String> log, @StepRef Transition second) {
    log.setOutValue("first");
    return second.setDelay(Duration.ofMillis(300));
  }

  @SimpleStepFunction
  static Transition second(@InOut(throwIfNull = true) InOutPrm<String> log, @Terminal Transition end) {
    log.setOutValue(log.getInValue() + " second");
    return end;
  }
}
