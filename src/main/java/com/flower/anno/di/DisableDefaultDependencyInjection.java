package com.flower.anno.di;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Detaches default DI profiles (registered with {@code registerDependencyInjectionProfile(type, instance,
 * true)}, attached to every Flow and EventProfile) from a Flow or EventProfile: either those listed in {@link
 * #value()}, or {@link #all()} of them.
 *
 * <p>A type's DI profiles are: the defaults, minus the disabled ones, plus its {@link Inject}. Listing a profile
 * that isn't a default of the engine has no effect. These are errors: listing a class that isn't a {@link
 * DependencyInjectionProfile}, listing a profile that is also in {@link Inject}, setting both {@link #value()}
 * and {@link #all()}, or neither. Not inherited by FlowSubTypes, and not allowed on abstract FlowTypes.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface DisableDefaultDependencyInjection {
  /** @return default DI profiles to detach */
  Class<?>[] value() default {};

  /** @return true to detach all default DI profiles; {@link Inject} still applies */
  boolean all() default false;
}
