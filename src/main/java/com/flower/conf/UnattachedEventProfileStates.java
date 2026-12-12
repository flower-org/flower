package com.flower.conf;

import java.util.logging.Logger;

/**
 * What {@link FlowResumer#resume} does with a {@link FlowResume} EventProfile state whose EventProfile isn't
 * attached to the Flow's actual class ({@code FlowerEngine.getEventProfiles(state.getClass())}), e.g. a saved
 * state of an EventProfile that a later {@code @EventProfiles} or default EventProfile change removed from the
 * Flow. Set with {@link FlowerEngine#setUnattachedEventProfileStates}; defaults to {@link #FAIL}.
 */
public enum UnattachedEventProfileStates {
  /** {@code resume} throws {@code IllegalArgumentException}, and the Flow doesn't start. */
  FAIL,
  /**
   * The state is dropped, with a WARNING logged via {@link #LOGGER}, and the Flow resumes without it.
   */
  WARN;

  /**
   * Logger ({@code com.flower.resume}) for dropped EventProfile states. Held here, and so for as long as an
   * engine exists, so handlers and levels set on it at startup aren't lost to java.util.logging's weakly held
   * loggers.
   */
  public static final Logger LOGGER = Logger.getLogger("com.flower.resume");
}
