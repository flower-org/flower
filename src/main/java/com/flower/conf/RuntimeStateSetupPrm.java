package com.flower.conf;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Which runtime state is set up in the current execution of a Flow, injected with {@link
 * com.flower.anno.params.common.RuntimeStateSetup}.
 *
 * <p>Runtime state (connections, subscriptions, caches, fields without {@code @Persist}) isn't saved, and has to be
 * established in every execution: when the Flow is started with {@code runFlow}, and when it's resumed with {@link
 * FlowResumer#resume} (resumes after {@code AFTER_FLOW} or {@code FLOW_EXCEPTION} don't execute). So every execution
 * starts with nothing set up, and functions establish what they need with {@link #ensure(Object, Supplier)}, the
 * same way for a fresh start and a resume. {@link #wasResumed()} tells them which one it is, e.g. for logical
 * recovery.
 *
 * <p>Setup is tracked per key: independent parts of the runtime state (e.g. a connection and a subscription) get
 * their own keys, and each is set up, deduplicated and retried on its own. Keys are compared with {@code equals};
 * use enum constants (e.g. {@code enum Runtime { CONNECTION, SUBSCRIPTION }}). {@link #ensure(Supplier)} and {@link
 * #isDone()} use a default key, which is just one more key: it doesn't cover the others. A key is done only once
 * its setup's future succeeds: set up synchronous state with {@code ensure} too, returning a completed future.
 *
 * <p>Every {@code ensure} call with the same key must pass a setup that establishes all of the runtime state that
 * key stands for: once one succeeds, no other runs for that key in this execution.
 *
 * <p>One instance per Flow execution, shared by its Step, Transit and Global functions. Thread-safe.
 */
public interface RuntimeStateSetupPrm {
  /**
   * Whether this execution was started with {@link FlowResumer#resume}, rather than {@code runFlow} or {@link
   * FlowResumer#start}.
   */
  boolean wasResumed();

  /** {@link #isDone(Object)} for the default key. */
  boolean isDone();

  /**
   * Whether {@code key} is set up, e.g. for diagnostics. Don't use it to decide whether to set up: call {@link
   * #ensure(Object, Supplier)}, which checks and sets up atomically.
   *
   * @param key a setup key
   * @return true if {@code key}'s setup succeeded in this execution
   */
  boolean isDone(Object key);

  /** {@link #ensure(Object, Supplier)} for the default key. */
  CompletableFuture<Boolean> ensure(Supplier<? extends CompletableFuture<?>> setup);

  /**
   * Sets up {@code key}'s runtime state once in this execution: starts {@code setup} unless it's done or running,
   * and marks it done once its future succeeds. Never blocks: returns a future the caller can compose with, e.g. a
   * Step function returning {@code setup.ensure(CONNECTION, () -> client.connect()).thenCompose(ran -> doWork())}.
   *
   * <ul>
   *   <li>Done: returns a completed {@code false}; {@code setup} isn't called.
   *   <li>Not done: calls {@code setup}, and returns a future completing with {@code true} once its future
   *       succeeds, and {@code key} is done.
   *   <li>A setup of {@code key} already running (e.g. started by another function): {@code setup} isn't called;
   *       returns a future completing when the running one does: {@code false} if it succeeds, or failing with it.
   *   <li>{@code setup} fails (throws, returns null, or its future fails): the returned future fails with its
   *       exception, and {@code key} stays not done, so the next call retries.
   * </ul>
   *
   * <p>Keys are independent: a setup may depend on another key's, e.g. {@code ensure(CONNECTION, connect)
   * .thenCompose(ran -> ensure(SUBSCRIPTION, subscribe))}. {@code setup} is called on the calling thread, so it
   * mustn't block (as Step functions mustn't): start asynchronous work and return its future.
   *
   * <p>Dependencies between setups must be acyclic. {@code setup} must not call {@code ensure} for its own key:
   * while it's being called, such a call throws {@link IllegalStateException}; from its asynchronous part, it would
   * wait for the running setup, which waits for it. Likewise, if A's setup ensures B and B's ensures A, each can
   * wait for the other forever; such cycles aren't detected.
   *
   * @param key a setup key, compared with {@code equals}
   * @param setup starts setting up {@code key}'s runtime state; its future completes once it's set up
   * @return completes with true if this call set up {@code key}, false if it was done or another call set it up;
   *     fails if setting up failed
   * @throws NullPointerException if {@code key} or {@code setup} is null, whether or not {@code key} is done
   * @throws IllegalStateException if called from inside {@code key}'s setup, while it's being called
   */
  CompletableFuture<Boolean> ensure(Object key, Supplier<? extends CompletableFuture<?>> setup);

  /**
   * A standalone instance, with nothing set up, e.g. to call a Step function directly in a unit test.
   *
   * @param resumed what {@link #wasResumed()} returns
   */
  static RuntimeStateSetupPrm of(boolean resumed) {
    return new RuntimeStateSetupImpl(resumed);
  }
}
