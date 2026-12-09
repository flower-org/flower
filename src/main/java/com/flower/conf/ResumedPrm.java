package com.flower.conf;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The resumed flag of a Flow instance, injected with {@link com.flower.anno.params.common.Resumed}.
 *
 * <p>Set when the Flow is started with {@link FlowResumer#resume}, before any of its functions run;
 * never set for a Flow started normally. Persisted Flow state is restored on resume, but runtime
 * state (connections, caches, subscriptions, fields without {@code @Persist}) isn't: a function checks
 * the flag to know that it has to rebuild it, and clears it once that's done.
 *
 * <p>Prefer {@link #restore(Supplier)}: it rebuilds runtime state exactly once, even if called by several
 * functions, without blocking, and keeps the flag set if rebuilding fails. All callers must pass the same
 * restorer, which rebuilds all of the runtime state.
 *
 * <p>One flag per Flow instance, shared by its Step, Transit and Global functions. Thread-safe.
 */
public interface ResumedPrm {
  /** True if the Flow was resumed and the flag hasn't been cleared since. */
  boolean isResumed();

  /**
   * Clears the flag. To be called after runtime state is restored by other means than {@link
   * #restore(Supplier)}, e.g. {@code if (resumed.isResumed()) { restoreRuntimeState(); resumed.reset(); }}.
   *
   * @throws IllegalStateException if called from inside {@link #restore(Supplier)}'s {@code restorer}, while
   *     it's being called
   */
  void reset();

  /**
   * If the flag is set, starts {@code restorer}, and clears the flag once its future succeeds. Never blocks:
   * returns a future the caller can compose with, e.g. a Step function returning {@code
   * resumed.restore(() -> client.connect()).thenCompose(ran -> doWork())}.
   *
   * <ul>
   *   <li>Not resumed (or already restored): returns a completed {@code false}; {@code restorer} isn't called.
   *   <li>Resumed: calls {@code restorer}, and returns a future completing with {@code true} once its future
   *       succeeds, and the flag is cleared.
   *   <li>A restore already running (e.g. started by another function): {@code restorer} isn't called; returns
   *       a future completing when the running one does: {@code false} if it succeeds, or failing with it.
   *   <li>{@code restorer} fails (throws, returns null, or its future fails): the returned future fails with
   *       its exception, and the flag stays set, so the next call retries.
   * </ul>
   *
   * <p>Only one {@code restorer} runs at a time, and once one succeeds, no other runs: every caller must pass
   * the same one, restoring all of the runtime state. {@code restorer} is called on the calling thread, so it
   * mustn't block (as Step functions mustn't): start asynchronous work and return its future.
   *
   * <p>{@code restorer} must not call {@code restore} or {@code reset}: while it's being called, such calls
   * throw {@link IllegalStateException}; from its asynchronous part, a {@code restore} call would wait for the
   * running restore, which waits for it.
   *
   * @param restorer starts restoring runtime state; its future completes once it's restored
   * @return completes with true if this call restored runtime state, false if there was nothing to restore or
   *     another call restored it; fails if restoring failed
   * @throws NullPointerException if {@code restorer} is null, whether or not the flag is set
   * @throws IllegalStateException if called from inside a {@code restorer}, while it's being called
   */
  CompletableFuture<Boolean> restore(Supplier<? extends CompletableFuture<?>> restorer);

  /**
   * A standalone flag, e.g. to call a Step function directly in a unit test.
   *
   * @param resumed initial value of the flag
   */
  static ResumedPrm of(boolean resumed) {
    return resumed ? new ResumedFlag() : ResumedFlag.NOT_RESUMED;
  }
}
