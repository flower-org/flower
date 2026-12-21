package com.flower.conf;

import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventType;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * A Flow put together by hand, to be started right after a given Event with {@link FlowResumer}.
 *
 * <p>"After" is exclusive: the Event's Event Functions don't run, for any EventProfile; everything that
 * follows the Event runs as in a normal run. What else is needed depends on the Event:
 *
 * <table>
 *   <caption>Data per start Event</caption>
 *   <tr><th>After</th><th>Needs</th><th>Runs next</th></tr>
 *   <tr><td>{@code BEFORE_FLOW}</td><td>-</td><td>{@code BEFORE_STEP} of the first Step</td></tr>
 *   <tr><td>{@code BEFORE_STEP}</td><td>{@link Builder#step step}</td><td>{@code BEFORE_STEP_ITERATION}</td></tr>
 *   <tr><td>{@code BEFORE_STEP_ITERATION}</td><td>step</td><td>{@code BEFORE_EXEC}</td></tr>
 *   <tr><td>{@code BEFORE_EXEC}</td><td>step</td><td>the Step Function</td></tr>
 *   <tr><td>{@code AFTER_EXEC}</td><td>step; the Step's result: {@link Builder#stepReturnValue return
 *       value} (default null) or {@link Builder#stepException exception} (only if the Transit Function
 *       catches it); for a Simple Step its Transition instead</td><td>{@code BEFORE_TRANSIT}</td></tr>
 *   <tr><td>{@code BEFORE_TRANSIT}</td><td>as {@code AFTER_EXEC}</td><td>the Transit Function (Simple
 *       Step: {@code AFTER_TRANSIT})</td></tr>
 *   <tr><td>{@code AFTER_TRANSIT}</td><td>step; Transition</td><td>{@code AFTER_STEP_ITERATION}</td></tr>
 *   <tr><td>{@code AFTER_STEP_ITERATION}</td><td>step; Transition</td><td>{@code AFTER_STEP} if the
 *       Transition leaves the Step, the delay, then the next Step or {@code AFTER_FLOW}</td></tr>
 *   <tr><td>{@code AFTER_STEP}</td><td>step; a Transition that leaves the Step</td><td>the delay, then
 *       {@code BEFORE_STEP} of the next Step, or {@code AFTER_FLOW}</td></tr>
 *   <tr><td>{@code AFTER_FLOW}</td><td>-</td><td>nothing: the Flow completes with its state</td></tr>
 *   <tr><td>{@code FLOW_EXCEPTION}</td><td>{@link Builder#flowException flow exception}</td><td>nothing:
 *       the Flow fails with the exception</td></tr>
 * </table>
 *
 * <p>The Transition is set with {@link Builder#nextStep} or {@link Builder#terminal}; its delay is the
 * remaining delay. EventProfile states not given get fresh instances, as in a normal run.
 *
 * @param <T> FlowType
 */
public final class FlowResume<T> {
  private final EventType afterEvent;
  private final T state;
  @Nullable private final FlowId flowId;
  private final Map<Class<?>, Object> eventProfileStates;
  @Nullable private final String step;
  private final boolean hasStepReturnValue;
  @Nullable private final Object stepReturnValue;
  @Nullable private final Throwable stepException;
  private final boolean hasTransition;
  @Nullable private final String nextStep;
  @Nullable private final Duration delay;
  @Nullable private final Throwable flowException;

  private FlowResume(Builder<T> builder) {
    this.afterEvent = builder.afterEvent;
    this.state = builder.state;
    this.flowId = builder.flowId;
    this.eventProfileStates = Collections.unmodifiableMap(new LinkedHashMap<>(builder.eventProfileStates));
    this.step = builder.step;
    this.hasStepReturnValue = builder.hasStepReturnValue;
    this.stepReturnValue = builder.stepReturnValue;
    this.stepException = builder.stepException;
    this.hasTransition = builder.hasTransition;
    this.nextStep = builder.nextStep;
    this.delay = builder.delay;
    this.flowException = builder.flowException;
  }

  /**
   * Starts building a Flow that starts right after {@code afterEvent}.
   *
   * @param afterEvent the Event the Flow starts after
   * @param state the Flow's state at that point
   * @param <T> FlowType
   * @return builder
   */
  public static <T> Builder<T> after(EventType afterEvent, T state) {
    return new Builder<>(afterEvent, state);
  }

  public EventType afterEvent() {
    return afterEvent;
  }

  public T state() {
    return state;
  }

  /** The Flow's id, or null to create a new one. */
  @Nullable
  public FlowId flowId() {
    return flowId;
  }

  /** EventProfile states by EventProfile class; EventProfiles not in it get fresh instances. */
  public Map<Class<?>, Object> eventProfileStates() {
    return eventProfileStates;
  }

  @Nullable
  public String step() {
    return step;
  }

  /** True if {@link Builder#stepReturnValue} was called, even with null. */
  public boolean hasStepReturnValue() {
    return hasStepReturnValue;
  }

  @Nullable
  public Object stepReturnValue() {
    return stepReturnValue;
  }

  @Nullable
  public Throwable stepException() {
    return stepException;
  }

  /** True if {@link Builder#nextStep} or {@link Builder#terminal} was called. */
  public boolean hasTransition() {
    return hasTransition;
  }

  /** The Transition's next Step; null for a terminal Transition, or if there's no Transition. */
  @Nullable
  public String nextStep() {
    return nextStep;
  }

  /** The Transition's remaining delay; null - no delay. */
  @Nullable
  public Duration delay() {
    return delay;
  }

  @Nullable
  public Throwable flowException() {
    return flowException;
  }

  /** Builds a {@link FlowResume}. Each setter can be called at most once. */
  public static final class Builder<T> {
    private final EventType afterEvent;
    private final T state;
    @Nullable private FlowId flowId;
    private final Map<Class<?>, Object> eventProfileStates = new LinkedHashMap<>();
    @Nullable private String step;
    private boolean hasStepReturnValue;
    @Nullable private Object stepReturnValue;
    @Nullable private Throwable stepException;
    private boolean hasTransition;
    @Nullable private String nextStep;
    @Nullable private Duration delay;
    @Nullable private Throwable flowException;

    private Builder(EventType afterEvent, T state) {
      this.afterEvent = Objects.requireNonNull(afterEvent, "afterEvent");
      this.state = Objects.requireNonNull(state, "state");
    }

    /** The Flow's id. Default: a new one. */
    public Builder<T> flowId(FlowId flowId) {
      checkNotSet(this.flowId == null, "flowId");
      this.flowId = Objects.requireNonNull(flowId, "flowId");
      return this;
    }

    /**
     * State of one of the Flow's EventProfiles, keyed by its class. Default: a fresh instance.
     *
     * <p>The EventProfile must be attached to the Flow's actual class, {@code
     * getEventProfiles(state.getClass())}, not to the type the {@code FlowResumer} was obtained for: {@code resume}
     * passes a FlowSubType's state on to the FlowSubType's resumer, and EventProfiles aren't inherited. Otherwise
     * {@code resume} fails, or drops the state with a warning, see {@code
     * FlowerEngine.setUnattachedEventProfileStates}.
     *
     * @throws IllegalArgumentException if its class isn't annotated with {@code @EventProfileContainer} (which
     *     isn't inherited, so a subclass of an EventProfile, e.g. an anonymous one, isn't an EventProfile either)
     */
    public Builder<T> eventProfileState(Object eventProfileState) {
      Objects.requireNonNull(eventProfileState, "eventProfileState");
      Class<?> type = eventProfileState.getClass();
      if (!type.isAnnotationPresent(EventProfileContainer.class)) {
        throw new IllegalArgumentException(
            String.format(
                "eventProfileState: [%s] isn't an EventProfile (annotated with @EventProfileContainer)",
                type.getName()));
      }
      checkNotSet(!eventProfileStates.containsKey(type), "eventProfileState of " + type.getName());
      eventProfileStates.put(type, eventProfileState);
      return this;
    }

    /** The current Step. */
    public Builder<T> step(String step) {
      checkNotSet(this.step == null, "step");
      this.step = Objects.requireNonNull(step, "step");
      return this;
    }

    /** The Step Function's return value, which may be null (e.g. a void Step Function). */
    public Builder<T> stepReturnValue(@Nullable Object stepReturnValue) {
      checkNotSet(!hasStepReturnValue && stepException == null, "step result");
      this.hasStepReturnValue = true;
      this.stepReturnValue = stepReturnValue;
      return this;
    }

    /** The Step Function's exception, passed to a Transit Function that catches it. */
    public Builder<T> stepException(Throwable stepException) {
      checkNotSet(!hasStepReturnValue && this.stepException == null, "step result");
      this.stepException = Objects.requireNonNull(stepException, "stepException");
      return this;
    }

    /** A Transition to {@code nextStep}, without delay. */
    public Builder<T> nextStep(String nextStep) {
      return nextStep(nextStep, null);
    }

    /** A Transition to {@code nextStep}, after the remaining {@code delay}; null - no delay. */
    public Builder<T> nextStep(String nextStep, @Nullable Duration delay) {
      setTransition(Objects.requireNonNull(nextStep, "nextStep"), delay);
      return this;
    }

    /** A terminal Transition, without delay. */
    public Builder<T> terminal() {
      return terminal(null);
    }

    /** A terminal Transition, after the remaining {@code delay}; null - no delay. */
    public Builder<T> terminal(@Nullable Duration delay) {
      setTransition(null, delay);
      return this;
    }

    /** The exception the Flow failed with. */
    public Builder<T> flowException(Throwable flowException) {
      checkNotSet(this.flowException == null, "flowException");
      this.flowException = Objects.requireNonNull(flowException, "flowException");
      return this;
    }

    public FlowResume<T> build() {
      return new FlowResume<>(this);
    }

    private void setTransition(@Nullable String nextStep, @Nullable Duration delay) {
      checkNotSet(!hasTransition, "transition");
      if (delay != null && delay.isNegative()) {
        throw new IllegalArgumentException("Transition delay can't be negative: " + delay);
      }
      this.hasTransition = true;
      this.nextStep = nextStep;
      this.delay = delay;
    }

    private static void checkNotSet(boolean notSet, String what) {
      if (!notSet) {
        throw new IllegalStateException(what + " is already set");
      }
    }
  }
}
