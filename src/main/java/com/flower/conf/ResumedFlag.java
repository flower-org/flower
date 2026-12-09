package com.flower.conf;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/** {@link ResumedPrm} implementation; obtain instances with {@link ResumedPrm#of(boolean)}. */
final class ResumedFlag implements ResumedPrm {
  private static final CompletableFuture<Boolean> NOT_RUN = CompletableFuture.completedFuture(false);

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
        public CompletableFuture<Boolean> restore(Supplier<? extends CompletableFuture<?>> restorer) {
          Objects.requireNonNull(restorer);
          return NOT_RUN;
        }

        @Override
        public String toString() {
          return "ResumedPrm{false}";
        }
      };

  private volatile boolean resumed = true;
  /** The running restore, completing once its restorer's future does; guarded by this. */
  @Nullable private CompletableFuture<Void> running;
  /** The thread calling a restorer, while it's being called; guarded by this. */
  @Nullable private Thread callingRestorer;

  ResumedFlag() {}

  @Override
  public boolean isResumed() {
    return resumed;
  }

  @Override
  public synchronized void reset() {
    checkNotCallingRestorer("reset");
    resumed = false;
  }

  @Override
  public CompletableFuture<Boolean> restore(Supplier<? extends CompletableFuture<?>> restorer) {
    Objects.requireNonNull(restorer);
    // Fast path once restored: resumed is volatile and cleared only after a restorer succeeds
    if (!resumed) {
      return NOT_RUN;
    }
    CompletableFuture<Void> done = new CompletableFuture<>();
    synchronized (this) {
      checkNotCallingRestorer("restore");
      if (!resumed) {
        return NOT_RUN;
      }
      CompletableFuture<Void> alreadyRunning = running;
      if (alreadyRunning != null) {
        return alreadyRunning.thenApply(v -> false);
      }
      running = done;
      callingRestorer = Thread.currentThread();
    }

    // Called outside the lock, so other threads never wait for it; its reentrant calls are rejected above
    CompletableFuture<?> restoring;
    try {
      restoring = Objects.requireNonNull(restorer.get(), "restorer returned null");
    } catch (Throwable t) {
      restoring = CompletableFuture.failedFuture(t);
    } finally {
      synchronized (this) {
        callingRestorer = null;
      }
    }
    restoring.whenComplete((v, t) -> finish(done, t));
    return done.thenApply(v -> true);
  }

  /** Ends the running restore: clears the flag if it succeeded; then completes the callers' futures. */
  private void finish(CompletableFuture<Void> done, @Nullable Throwable failure) {
    synchronized (this) {
      running = null;
      if (failure == null) {
        resumed = false;
      }
    }
    // Outside the lock: callers' continuations may call restore() again, e.g. to retry
    if (failure == null) {
      done.complete(null);
    } else {
      done.completeExceptionally(
          failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
    }
  }

  /** Rejects calls made from inside a restorer while it's being called: they'd break the guarantees above. */
  private void checkNotCallingRestorer(String method) {
    if (callingRestorer == Thread.currentThread()) {
      throw new IllegalStateException("ResumedPrm." + method + "() called from inside restore()'s restorer");
    }
  }

  @Override
  public String toString() {
    return "ResumedPrm{" + resumed + '}';
  }
}
