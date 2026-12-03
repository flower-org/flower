package com.flower.anno.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Event Handler Function and its Binding to EventType-s. Function must be static. Function must
 * return void or CompletableFuture&lt;Void&gt;
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
public @interface EventFunction {
  /**
   * Event Handler name. If not specified, reflection will be used to get a corresponding method
   * name.
   *
   * @return Event Handler name
   */
  String name() default "";

  /** @return Event Types to bind an Event Function to */
  EventType[] types();

  /** @return Concurrency level */
  Concurrency concurrency() default Concurrency.NON_BLOCKING;

  /** {@link #finalizerPriority()} of FINALIZERs that run before all others. */
  int FIRST = Integer.MIN_VALUE;

  /** The default {@link #finalizerPriority()}. */
  int DEFAULT = 1;

  /** {@link #finalizerPriority()} of FINALIZERs that run after all others. */
  int LAST = Integer.MAX_VALUE;

  /**
   * {@link Concurrency#FINALIZER} only: the order of the FINALIZER Event Functions of an Event, across all
   * EventProfiles of the Flow. Lower runs first; any int, including negative ones, from {@link #FIRST} to
   * {@link #LAST}; the default is {@link #DEFAULT} (1). FINALIZERs with equal priorities run in order of
   * EventProfile name, then Event Function name.
   *
   * <p>Setting it on other concurrencies fails at {@code initialize()}.
   *
   * @return FINALIZER priority
   */
  int finalizerPriority() default DEFAULT;
}
