package com.flower.engine.runner;

import com.flower.conf.FlowSchedulingException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The engine's scheduler: delegates everything, and turns the delegate's {@link RejectedExecutionException}s into
 * {@link FlowSchedulingException}s, so a Flow stopped by the engine's scheduler can be told apart from one whose own
 * code threw a {@code RejectedExecutionException}. Only rejections of submitting are turned; the tasks themselves
 * run unchanged.
 */
public final class EngineScheduler extends AbstractExecutorService implements ScheduledExecutorService {
  private final ScheduledExecutorService delegate;

  public EngineScheduler(ScheduledExecutorService delegate) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
  }

  /** {@code scheduler}, wrapped unless it already is. */
  public static ScheduledExecutorService of(ScheduledExecutorService scheduler) {
    return scheduler instanceof EngineScheduler ? scheduler : new EngineScheduler(scheduler);
  }

  private static FlowSchedulingException rejected(RejectedExecutionException e) {
    return new FlowSchedulingException("The engine's scheduler refused a task: " + e.getMessage(), e);
  }

  @Override
  public void execute(Runnable command) {
    try {
      delegate.execute(command);
    } catch (FlowSchedulingException e) {
      throw e;
    } catch (RejectedExecutionException e) {
      throw rejected(e);
    }
  }

  @Override
  public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
    try {
      return delegate.schedule(command, delay, unit);
    } catch (FlowSchedulingException e) {
      throw e;
    } catch (RejectedExecutionException e) {
      throw rejected(e);
    }
  }

  @Override
  public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
    try {
      return delegate.schedule(callable, delay, unit);
    } catch (FlowSchedulingException e) {
      throw e;
    } catch (RejectedExecutionException e) {
      throw rejected(e);
    }
  }

  @Override
  public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) {
    try {
      return delegate.scheduleAtFixedRate(command, initialDelay, period, unit);
    } catch (FlowSchedulingException e) {
      throw e;
    } catch (RejectedExecutionException e) {
      throw rejected(e);
    }
  }

  @Override
  public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) {
    try {
      return delegate.scheduleWithFixedDelay(command, initialDelay, delay, unit);
    } catch (FlowSchedulingException e) {
      throw e;
    } catch (RejectedExecutionException e) {
      throw rejected(e);
    }
  }

  @Override
  public void shutdown() {
    delegate.shutdown();
  }

  @Override
  public List<Runnable> shutdownNow() {
    return delegate.shutdownNow();
  }

  @Override
  public boolean isShutdown() {
    return delegate.isShutdown();
  }

  @Override
  public boolean isTerminated() {
    return delegate.isTerminated();
  }

  @Override
  public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
    return delegate.awaitTermination(timeout, unit);
  }
}
