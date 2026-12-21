package com.flower.engine.runner;

import com.flower.utilities.FuturesTool;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowId;
import java.util.concurrent.CompletableFuture;

public class SimpleFlowFuture<T> implements FlowFuture<T> {
  final FlowId flowId;
  final CompletableFuture<T> future;

  public SimpleFlowFuture(FlowId flowId, CompletableFuture<T> future) {
    this.flowId = flowId;
    this.future = future;
  }

  @Override
  public FlowId getFlowId() {
    return flowId;
  }

  @Override
  public CompletableFuture<T> getFuture() {
    // The engine's own future stays private: cancelling or completing a caller's copy must not end the Flow's
    // registration as active, or tell anyone else it ended, while it still runs
    return FuturesTool.copyOf(future);
  }
}
