package com.flower.conf;

/**
 * The resumed flag of a Flow instance, injected with {@link com.flower.anno.params.common.Resumed}.
 *
 * <p>Set when the Flow is started with {@link FlowResumer#resume}, before any of its functions run;
 * never set for a Flow started normally. Persisted Flow state is restored on resume, but runtime
 * state (connections, caches, subscriptions, fields without {@code @Persist}) isn't: a function checks
 * the flag to know that it has to rebuild it, and clears it once that's done.
 *
 * <p>Prefer {@link #restore(Runnable)}: it rebuilds runtime state exactly once, even if called by
 * several functions, possibly concurrently, and keeps the flag set if rebuilding fails. All callers must
 * pass the same restorer, which rebuilds all of the runtime state.
 *
 * <p>One flag per Flow instance, shared by its Step, Transit and Global functions. Thread-safe.
 */
public interface ResumedPrm {
  /** True if the Flow was resumed and the flag hasn't been cleared since. */
  boolean isResumed();

  /**
   * Clears the flag. To be called after runtime state is restored successfully, e.g. {@code if
   * (resumed.isResumed()) { restoreRuntimeState(); resumed.reset(); }}; {@link #restore(Runnable)} does
   * that, thread-safely.
   *
   * @throws IllegalStateException if called from inside {@link #restore(Runnable)}'s {@code restorer}
   */
  void reset();

  /**
   * If the flag is set, runs {@code restorer}, then clears the flag. Calls are serialized: a call made
   * while another one is running {@code restorer} waits for it to finish, so it never sees half-restored
   * state, and then doesn't run its own {@code restorer} if the first one succeeded. If {@code restorer}
   * throws, the exception is rethrown and the flag stays set, so the next call retries.
   *
   * <p>Only one {@code restorer} ever runs, so every caller must pass the same one, restoring all of the
   * runtime state: don't restore one part in one function and another part in another.
   * {@code restorer} must not call {@code restore} or {@code reset} itself.
   *
   * <p>{@code restorer} runs on the calling thread and should be quick, as Step functions mustn't
   * block: e.g. create clients or caches lazily rather than connect.
   *
   * <p>Synchronous only: the flag is cleared as soon as {@code restorer} returns, so asynchronous work it
   * starts may still be running, or fail later. To restore asynchronously, check {@link #isResumed()}
   * and call {@link #reset()} once the restoring future succeeds, e.g. {@code
   * restoreAsync().thenRun(resumed::reset)}; this isn't serialized, so concurrent functions may restore
   * more than once.
   *
   * @return true if this call ran {@code restorer} successfully
   * @throws NullPointerException if {@code restorer} is null, whether or not the flag is set
   * @throws IllegalStateException if called from inside a {@code restorer}
   */
  boolean restore(Runnable restorer);

  /**
   * A standalone flag, e.g. to call a Step function directly in a unit test.
   *
   * @param resumed initial value of the flag
   */
  static ResumedPrm of(boolean resumed) {
    return resumed ? new ResumedFlag() : ResumedFlag.NOT_RESUMED;
  }
}
