package com.flower.conf;

import java.util.concurrent.CompletableFuture;

public interface FlowFuture<T> {
  FlowId getFlowId();

  /**
   * The Flow's result: completes when the Flow has ended, after its {@code AFTER_FLOW} or {@code FLOW_EXCEPTION}
   * Events. Each call returns a new copy of the engine's own future: cancelling or completing it affects only that
   * copy, and doesn't stop the Flow, which keeps running and still counts as active (e.g. for resuming its
   * FlowId). Flower has no way to stop a running Flow.
   */
  CompletableFuture<T> getFuture();
}
