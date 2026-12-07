package com.flower.anno.params.events;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Flow State parameter: the Flow's state object itself. For use in FINALIZER Event Functions only, in any
 * Event.
 *
 * <p>Parameter type must be the Flow's type or one of its supertypes, generic arguments included, e.g.
 * {@code Object} in an EventProfile shared by several Flow types; checked at {@code initialize()}. An
 * {@code @EventCall} may declare the Global Function's type or a narrower one, not a wider one.
 *
 * <p>FINALIZER only, because that's the only place where all other blocking Event Functions of the Event are
 * done, and none run concurrently, so the state seen is consistent. NON_BLOCKING Event Functions, of this or
 * earlier Events, may still be running, though: they can't update state through parameters, but can change
 * mutable objects the state refers to, and nothing makes a read atomic against that. So data read this way
 * must not be changed by NON_BLOCKING Event Functions. Read what you need in the function's body: a FINALIZER
 * returning a future (e.g. an async write) should take its copy (e.g. serialize) before returning it, so the
 * copy is taken before the Flow moves on to later Events and Steps.
 *
 * <p><b>Read-only by contract.</b> This is the live object, not a copy: Event Functions must not change it
 * (Event Functions can't write Flow state). Meant for reading the whole state at once, e.g. to persist it;
 * to read single fields, use {@link InFromFlow}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER})
public @interface FlowState {
  /**
   * Function parameter name. Recommended to specify explicitly, since parameter names via
   * reflection look like (arg0, arg1, arg2, ...) in release builds. If not specified, reflection
   * will be used to get a corresponding parameter name.
   *
   * @return Parameter name
   */
  String name() default "";
}
