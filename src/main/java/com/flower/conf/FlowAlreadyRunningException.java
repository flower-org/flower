package com.flower.conf;

/**
 * A Flow can't be resumed with a FlowId that a Flow running in the same engine has: the engine refuses it, and
 * nothing starts. Unlike other refusals, it's temporary: the same resume can succeed once that Flow ends.
 */
public class FlowAlreadyRunningException extends IllegalArgumentException {
  private static final long serialVersionUID = 1L;

  private final FlowId flowId;

  public FlowAlreadyRunningException(FlowId flowId) {
    super("Flow [" + flowId + "] is already running");
    this.flowId = flowId;
  }

  /** The FlowId of the running Flow. */
  public FlowId flowId() {
    return flowId;
  }
}
