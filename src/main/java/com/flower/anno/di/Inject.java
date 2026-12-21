package com.flower.anno.di;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Attaches {@link DependencyInjectionProfile}s to a Flow or EventProfile, in addition to the engine's default
 * DI profiles (see {@link DisableDefaultDependencyInjection}). Its {@code @State(init = Init.INJECTED)} fields
 * are filled from the attached profiles, by name.
 *
 * <p>Like {@code @EventProfiles}: not inherited by FlowSubTypes ({@code @FlowType(extendz)}), which repeat what
 * they need, and not allowed on abstract FlowTypes. An EventProfile gets its own {@code @Inject} plus the defaults,
 * not the DI profiles of the Flow it's attached to. Listed profiles must be registered before the types that
 * attach them. Listing a class that isn't a {@link DependencyInjectionProfile}, or a profile that is also in
 * {@link DisableDefaultDependencyInjection}, is an error.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface Inject {
  /** @return DI profile types */
  Class<?>[] value() default {};
}
