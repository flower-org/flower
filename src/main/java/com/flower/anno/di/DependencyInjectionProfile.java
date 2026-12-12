package com.flower.anno.di;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a Dependency Injection profile type: a class or interface whose {@link DependencyInjectionState}
 * getters provide shared, engine-wide dependencies (API clients, repositories, clocks, ...) to Flows and
 * EventProfiles.
 *
 * <p>Unlike an EventProfile, whose state is created for every Flow, a DI profile is a single instance,
 * registered with the engine ({@code registerDependencyInjectionProfile(type, instance)}) and shared by all
 * Flows, concurrently. Flows and EventProfiles attach it by type with {@link Inject}, so production code can
 * register a real implementation and tests a mock. Can't be generic. See docs/dependency-injection.md.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface DependencyInjectionProfile {}
