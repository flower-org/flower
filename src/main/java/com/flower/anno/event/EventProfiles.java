package com.flower.anno.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Binds EventProfiles to a Flow, in addition to the engine's default EventProfiles (see {@link
 * DisableDefaultEventProfiles}).
 *
 * <p>Not inherited by FlowSubTypes ({@code @FlowType(extendz)}): each concrete FlowType lists the EventProfiles
 * it needs, including its FlowSuperType's. Not allowed on abstract FlowTypes, which never run and get no
 * EventProfiles, not even defaults. Listing a profile that is also in the FlowType's {@link
 * DisableDefaultEventProfiles} is an error.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface EventProfiles {
  /** @return Event profiles */
  Class<?>[] value() default {};
}
