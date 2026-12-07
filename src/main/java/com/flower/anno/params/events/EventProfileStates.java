package com.flower.anno.params.events;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * EventProfile States parameter: the states of all EventProfiles of the Flow, including the calling one, by
 * EventProfile class. For use in FINALIZER Event Functions only, in any Event.
 *
 * <p>Parameter type must be able to hold a {@code Map<Class<?>, Object>}, generic arguments included: e.g.
 * {@code Map<Class<?>, Object>} or {@code Map<?, ?>}, not {@code Map<String, Integer>}; checked at
 * {@code initialize()}. The map is unmodifiable.
 *
 * <p>FINALIZER only, because that's the only place where all other blocking Event Functions of the Event are
 * done, and none run concurrently, so the states seen are consistent. NON_BLOCKING Event Functions, of this or
 * earlier Events, may still be running, though: they can't update state through parameters, but can change
 * mutable objects the states refer to, and nothing makes a read atomic against that. So data read this way
 * must not be changed by NON_BLOCKING Event Functions. Read what you need in the function's body: a FINALIZER
 * returning a future (e.g. an async write) should take its copy (e.g. serialize) before returning it, so the
 * copy is taken before the Flow moves on to later Events and Steps.
 *
 * <p><b>Read-only by contract.</b> These are the live objects, not copies: Event Functions must not change
 * them, and update their own EventProfile state with {@code @Out} / {@code @InOut} only. Meant for reading
 * all states at once, e.g. to persist them.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER})
public @interface EventProfileStates {
  /**
   * Function parameter name. Recommended to specify explicitly, since parameter names via
   * reflection look like (arg0, arg1, arg2, ...) in release builds. If not specified, reflection
   * will be used to get a corresponding parameter name.
   *
   * @return Parameter name
   */
  String name() default "";
}
