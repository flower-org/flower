package com.flower.conf;

import java.time.Duration;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * Starts a Flow at a given point of its execution, see {@link FlowResume}: e.g. to debug a Flow from a
 * hand-made state, or to resume a saved Flow.
 *
 * <p>Obtained with {@code Flower.getFlowResumer(Class)}.
 *
 * @param <T> FlowType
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
   * @throws IllegalArgumentException if {@code resume} doesn't fit the FlowType, e.g. names an unknown Step,
   *     lacks data its start Event needs, or has data it doesn't allow
   */
  FlowFuture<T> resume(FlowResume<T> resume);

  /**
   * Runs a Flow that never started, from the very beginning, {@code BEFORE_FLOW} included: {@code runFlow}, for a
   * Flow whose id was given out before, e.g. one submitted by another process. Not a resume: every Event fires as in
   * a normal run, and {@link RuntimeStateSetupPrm#wasResumed()} is false.
   *
   * @param flowId the Flow's id
   * @param state the Flow's initial state
   * @param eventProfileStates EventProfile states by EventProfile class; EventProfiles not in it get fresh
   *     instances. One that isn't attached to the Flow is handled as in {@link #resume}
   * @param delay how long to wait before {@code BEFORE_FLOW}; null - don't. The Flow counts as running meanwhile
   * @return Flow instance in a final state
   * @throws FlowAlreadyRunningException if a Flow with {@code flowId} is running in this engine
   * @throws IllegalArgumentException if {@code delay} is negative, or an EventProfile state isn't of an attached
   *     EventProfile
   */
  FlowFuture<T> start(
      FlowId flowId, T state, Map<Class<?>, Object> eventProfileStates, @Nullable Duration delay);
}
