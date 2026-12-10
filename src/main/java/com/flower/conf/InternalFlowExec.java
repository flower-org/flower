package com.flower.conf;

import java.time.Duration;
import java.util.Set;

public interface InternalFlowExec<T> extends FlowExec<T> {
  FlowFuture<T> runChildFlow(FlowId parentFlowId, T flow);

  FlowFuture<T> runChildFlow(FlowId parentFlowId, T flow, Duration startupDelay);

  /**
   * @return EventProfiles attached to this Flow type, after defaults and {@code @DisableDefaultEventProfiles};
   *     unmodifiable
   */
  Set<Class<?>> getEventProfiles();
}
