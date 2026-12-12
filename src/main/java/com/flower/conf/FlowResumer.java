package com.flower.conf;

/**
 * Starts a Flow at a given point of its execution, see {@link FlowResume}: e.g. to debug a Flow from a
 * hand-made state, or to resume a saved Flow.
 *
 * <p>Obtained with {@code Flower.getFlowResumer(Class)}.
 *
 * @param <T> Flow type
 */
public interface FlowResumer<T> {
  /**
   * Runs the Flow right after {@link FlowResume#afterEvent()}: that Event's Event Functions don't run,
   * everything that follows it runs as in a normal run. As in a normal run, the execution starts with no runtime
   * state set up ({@link RuntimeStateSetupPrm}), whose {@link RuntimeStateSetupPrm#wasResumed()} is true, and
   * non-terminal resumes inject {@code
   * @State(init = Init.INJECTED)} fields on the Flow state and EventProfile states (see {@link
   * FlowerEngine#setPresetInjectedFields}; resumes after {@code AFTER_FLOW} or {@code FLOW_EXCEPTION}
   * don't run or inject).
   *
   * @param resume where to start, and the Flow's state there
   * @return Flow instance in a final state
   * @throws IllegalArgumentException if {@code resume} doesn't fit the Flow type, e.g. names an unknown Step,
   *     lacks data its start Event needs, or has data it doesn't allow
   */
  FlowFuture<T> resume(FlowResume<T> resume);
}
