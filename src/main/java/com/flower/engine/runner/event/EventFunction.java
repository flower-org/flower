package com.flower.engine.runner.event;

import com.flower.anno.event.Concurrency;
import com.flower.engine.runner.callfunc.FunctionCallContext;

public class EventFunction {
  public final String functionName;
  public final Concurrency concurrency;
  public final FunctionCallContext functionCallContext;
  /** FINALIZER order, see {@code @EventFunction(finalizerPriority)}. */
  public final int finalizerPriority;

  public EventFunction(
      String functionName, Concurrency concurrency, int finalizerPriority, FunctionCallContext functionCallContext) {
    this.functionName = functionName;
    this.concurrency = concurrency;
    this.finalizerPriority = finalizerPriority;
    this.functionCallContext = functionCallContext;
  }
}
