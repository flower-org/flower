package com.flower.conf;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/** {@link RuntimeStateSetupPrm} implementation; obtain instances with {@link RuntimeStateSetupPrm#of(boolean)}. */
final class RuntimeStateSetupImpl implements RuntimeStateSetupPrm {

  /** The key of {@link #ensure(Supplier)} and {@link #isDone()}. */
  static final Object DEFAULT_KEY =
      new Object() {
        @Override
        public String toString() {
          return "DEFAULT";
        }
      };

  /** The setup state of one key. */
  private static final class KeySetup {
    volatile boolean done;
    /** The running setup, completing once its future does; guarded by this. */
    @Nullable CompletableFuture<Void> running;
    /** The thread calling the setup, while it's being called; guarded by this. */
    @Nullable Thread callingSetup;
  }

  private final boolean resumed;
  /** ConcurrentHashMap allocates its table on first use, so executions that don't set anything up stay cheap. */
  private final ConcurrentHashMap<Object, KeySetup> keys = new ConcurrentHashMap<>();

  RuntimeStateSetupImpl(boolean resumed) {
    this.resumed = resumed;
  }

  @Override
  public boolean wasResumed() {
    return resumed;
  }

  @Override
  public boolean isDone() {
    return isDone(DEFAULT_KEY);
  }

  @Override
  public boolean isDone(Object key) {
    KeySetup setup = keys.get(Objects.requireNonNull(key, "key"));
    return setup != null && setup.done;
  }

  @Override
  public CompletableFuture<Boolean> ensure(Supplier<? extends CompletableFuture<?>> setup) {
    return ensure(DEFAULT_KEY, setup);
  }

  @Override
  public CompletableFuture<Boolean> ensure(Object key, Supplier<? extends CompletableFuture<?>> setup) {
    Objects.requireNonNull(setup, "setup");
    KeySetup state = keySetup(key);
    // Fast path once done: done is volatile and set only after a setup succeeds. A new future each time: a shared
    // completed one could be changed for every caller with obtrudeValue / obtrudeException
    if (state.done) {
      return CompletableFuture.completedFuture(false);
    }
    CompletableFuture<Void> finished = new CompletableFuture<>();
    synchronized (state) {
      checkNotCallingSetup(state, key);
      if (state.done) {
        return CompletableFuture.completedFuture(false);
      }
      CompletableFuture<Void> alreadyRunning = state.running;
      if (alreadyRunning != null) {
        return alreadyRunning.thenApply(v -> false);
      }
      state.running = finished;
      state.callingSetup = Thread.currentThread();
    }

    // Called outside the lock, so other threads never wait for it; its reentrant calls are rejected above
    CompletableFuture<?> settingUp;
    try {
      settingUp = Objects.requireNonNull(setup.get(), "setup returned null");
    } catch (Throwable t) {
      settingUp = CompletableFuture.failedFuture(t);
    } finally {
      synchronized (state) {
        state.callingSetup = null;
      }
    }
    settingUp.whenComplete((v, t) -> finish(state, finished, t));
    return finished.thenApply(v -> true);
  }

  private KeySetup keySetup(Object key) {
    return keys.computeIfAbsent(Objects.requireNonNull(key, "key"), k -> new KeySetup());
  }

  /** Ends the running setup: marks the key done if it succeeded; then completes the callers' futures. */
  private static void finish(KeySetup state, CompletableFuture<Void> finished, @Nullable Throwable failure) {
    synchronized (state) {
      state.running = null;
      if (failure == null) {
        state.done = true;
      }
    }
    // Outside the lock: callers' continuations may call ensure() again, e.g. to retry
    if (failure == null) {
      finished.complete(null);
    } else {
      finished.completeExceptionally(
          failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
    }
  }

  /** Rejects calls made from inside a key's setup, for that key, while it's being called. */
  private static void checkNotCallingSetup(KeySetup state, Object key) {
    if (state.callingSetup == Thread.currentThread()) {
      throw new IllegalStateException(
          "RuntimeStateSetupPrm.ensure() called for key [" + key + "] from inside its own setup");
    }
  }

  @Override
  public String toString() {
    StringBuilder done = new StringBuilder();
    keys.forEach(
        (key, setup) -> {
          if (setup.done) done.append(done.length() == 0 ? "" : ", ").append(key);
        });
    return "RuntimeStateSetupPrm{resumed=" + resumed + ", done=[" + done + "]}";
  }
}
