package com.flower.anno.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Detaches EventProfiles from a Flow: default EventProfiles (registered with {@code registerEventProfile(type,
 * true)}, attached to every Flow), or ones inherited from a parent Flow ({@code @FlowType(extendz)}).
 *
 * <p>A Flow's EventProfiles are: the defaults (unless {@link #disableAllExternal()}), plus its {@link
 * EventProfiles}, minus {@link #value()}. Inherited by child Flows, which can re-enable a profile by listing it in
 * their own {@link EventProfiles}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface DisableEventProfiles {
  /** @return EventProfiles to detach from the Flow, e.g. some of the defaults */
  Class<?>[] value() default {};

  /**
   * @return true to attach no default EventProfiles, nor the parent Flow's; the Flow's own {@link EventProfiles}
   *     still apply
   */
  boolean disableAllExternal() default false;
}
