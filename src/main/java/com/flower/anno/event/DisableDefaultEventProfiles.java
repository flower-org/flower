package com.flower.anno.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Detaches default EventProfiles (registered with {@code registerEventProfile(type, true)}, attached to every
 * Flow) from a Flow: either those listed in {@link #value()}, or {@link #all()} of them.
 *
 * <p>A Flow's EventProfiles are: the defaults, minus the disabled ones, plus its {@link EventProfiles}. Listing a
 * profile that isn't a default of the engine has no effect, since defaults are per engine. These are errors:
 * listing a class that isn't an {@link EventProfileContainer}, listing a profile that is also in the Flow's
 * {@link EventProfiles}, setting both {@link #value()} and {@link #all()}, or neither.
 *
 * <p>Not inherited by FlowSubTypes ({@code @FlowType(extendz)}), and not allowed on abstract FlowTypes, which never
 * run and get no EventProfiles, not even defaults.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface DisableDefaultEventProfiles {
  /** @return default EventProfiles to detach from the Flow */
  Class<?>[] value() default {};

  /**
   * @return true to detach all default EventProfiles, including ones registered later; the Flow's own {@link
   *     EventProfiles} still apply
   */
  boolean all() default false;
}
