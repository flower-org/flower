package com.flower.conf;

import java.util.Objects;

/** {@link ResumedPrm} implementation; obtain instances with {@link ResumedPrm#of(boolean)}. */
final class ResumedFlag implements ResumedPrm {
  /** Never set; shared by all Flows that weren't resumed. */
  static final ResumedPrm NOT_RESUMED =
      new ResumedPrm() {
        @Override
        public boolean isResumed() {
          return false;
        }

        @Override
        public void reset() {}

        @Override
        public boolean restore(Runnable restorer) {
          Objects.requireNonNull(restorer);
          return false;
        }

        @Override
        public String toString() {
          return "ResumedPrm{false}";
        }
      };

  private volatile boolean resumed = true;

  /** True while restorer runs; guarded by this. Only the restoring thread can see it set. */
  private boolean restoring = false;

  ResumedFlag() {}

  @Override
  public boolean isResumed() {
    return resumed;
  }

  @Override
  public synchronized void reset() {
    checkNotRestoring("reset");
    resumed = false;
  }

  @Override
  public boolean restore(Runnable restorer) {
    Objects.requireNonNull(restorer);
    // Fast path once restored: resumed is volatile and cleared only after restorer completes
    if (!resumed) {
      return false;
    }
    synchronized (this) {
      checkNotRestoring("restore");
      if (!resumed) {
        return false;
      }
      restoring = true;
      try {
        restorer.run();
      } finally {
        restoring = false;
      }
      resumed = false;
      return true;
    }
  }

  /**
   * Rejects calls made from inside restorer: the monitor is reentrant, so they'd clear the flag before
   * restorer completes, breaking the retry if it fails and letting other threads skip the wait.
   */
  private void checkNotRestoring(String method) {
    if (restoring) {
      throw new IllegalStateException("ResumedPrm." + method + "() called from inside restore()'s restorer");
    }
  }

  @Override
  public String toString() {
    return "ResumedPrm{" + resumed + '}';
  }
}
