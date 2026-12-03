package com.flower.engine.runner.step;

import com.flower.anno.event.EventType;
import javax.annotation.Nullable;

/**
 * Where a Step iteration starts: at its beginning, or right after one of its Events, with the data the rest
 * of the iteration needs.
 *
 * <ul>
 *   <li>{@code after == null}: the beginning, {@code BEFORE_STEP_ITERATION} fires;
 *   <li>{@code BEFORE_STEP_ITERATION}, {@code BEFORE_EXEC}: no data;
 *   <li>{@code AFTER_EXEC}, {@code BEFORE_TRANSIT}: the Step Function's {@code returnValue} or {@code
 *       exception}; for a Simple Step its {@code transition} instead;
 *   <li>{@code AFTER_TRANSIT}: the {@code transition}.
 * </ul>
 */
public final class StepStart {
  public static final StepStart BEGINNING = new StepStart(null, null, null, null);

  @Nullable private final EventType after;
  @Nullable private final Object returnValue;
  @Nullable private final Throwable exception;
  @Nullable private final InternalTransition transition;

  public StepStart(
      @Nullable EventType after,
      @Nullable Object returnValue,
      @Nullable Throwable exception,
      @Nullable InternalTransition transition) {
    this.after = after;
    this.returnValue = returnValue;
    this.exception = exception;
    this.transition = transition;
  }

  /** The Event the iteration starts after; null - at the beginning. */
  @Nullable
  public EventType after() {
    return after;
  }

  @Nullable
  public Object returnValue() {
    return returnValue;
  }

  @Nullable
  public Throwable exception() {
    return exception;
  }

  @Nullable
  public InternalTransition transition() {
    return transition;
  }
}
