package com.flower.conf;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import javax.annotation.Nullable;

/**
 * The engine's scheduler refused a task of the Flow, e.g. because it's shutting down: the Flow stopped because of
 * the engine, not because of anything it did. Thrown only for the engine's own scheduler, so it tells such a stop
 * apart from a {@link RejectedExecutionException} thrown by the Flow's own code.
 *
 * <p>The Flow fails with it as usual ({@code FLOW_EXCEPTION}, a failed {@link FlowFuture}), but it hasn't failed as
 * such: e.g. a persistence layer keeps its last checkpoint, for the Flow to continue from elsewhere.
 */
public class FlowSchedulingException extends RejectedExecutionException {
  private static final long serialVersionUID = 1L;

  public FlowSchedulingException(String message, @Nullable Throwable cause) {
    super(message, cause);
  }

  /**
   * Whether {@code error}, its causes, or their suppressed exceptions include a {@link FlowSchedulingException}.
   * Cycles among causes are fine: each exception is checked once.
   */
  public static boolean isCause(@Nullable Throwable error) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Deque<Throwable> toCheck = new ArrayDeque<>();
    if (error != null) {
      toCheck.add(error);
    }
    while (!toCheck.isEmpty()) {
      Throwable current = toCheck.poll();
      if (!seen.add(current)) {
        continue;
      }
      if (current instanceof FlowSchedulingException) {
        return true;
      }
      Throwable cause = current.getCause();
      if (cause != null) {
        toCheck.add(cause);
      }
      Collections.addAll(toCheck, current.getSuppressed());
    }
    return false;
  }
}
