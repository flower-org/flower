package com.flower.conf;

import java.util.concurrent.CompletableFuture;
import javax.annotation.Nullable;

/**
 * In the end I decided to make it parameterized with FlowType, because it appears useful to have mermaid diagram reflect
 * which FlowTypes' states you're trying to sync on, similarly to how it's important to know which FlowTypes of child
 * Flows you're spawning with FlowFactory.
 */
public interface FlowRepoPrm<T> {
  //TODO: return FlowFuture instead?
  @Nullable
  CompletableFuture<T> getFlowFuture(FlowId flowId);
}
