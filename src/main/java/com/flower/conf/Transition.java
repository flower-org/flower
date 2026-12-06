package com.flower.conf;

import java.time.Duration;
import javax.annotation.Nullable;

/**
 * Where a Flow goes after a Step iteration: to a Step, or terminal, possibly after a delay. Immutable: e.g. a
 * {@code @TransitionInfo} parameter can be read, but changing it has no effect on the Flow.
 */
public interface Transition {
  /**
   * Doesn't change this Transition.
   *
   * @param delay delay before the next Step (or before finishing, if terminal); null - no delay
   * @return a copy of this Transition with the given delay
   */
  Transition setDelay(@Nullable Duration delay);

  /** @return the next Step's name; null for a terminal Transition */
  @Nullable
  String stepName();

  /** @return true if the Flow finishes after this Transition */
  boolean isTerminal();

  /** @return delay before the next Step (or before finishing, if terminal); null - no delay */
  @Nullable
  Duration delay();
}
