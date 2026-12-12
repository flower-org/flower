package com.flower.anno.di;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a getter of a {@link DependencyInjectionProfile} that provides a dependency, injected into the
 * {@code @State(init = Init.INJECTED)} fields of the same name. It must be non-static, non-private, non-generic,
 * with no parameters, a non-void return type, and not {@code @Nullable}, nor may any override or implementation of
 * it be. It may be declared in a supertype of the profile type, and Java's override rules apply: overrides needn't
 * repeat the annotation, the most specific (covariant) return type is the provided type, and an annotated override
 * can rename it. It's called once per injected field per Flow creation, concurrently, so it must be thread-safe
 * and cheap.
 *
 * <p>It must return a dependency managed outside the Flow (created and closed by the application), never acquire a
 * per-Flow resource that needs cleanup: injection isn't transactional (fields injected before a failing getter stay
 * set), and a Flow failing while it's created fires no Events, so nothing would release it. See
 * docs/dependency-injection.md, "Failures and retries".
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
public @interface DependencyInjectionState {
  /**
   * @return the provided dependency's name; if not set, derived from the method name: {@code getKucoinClient()}
   *     and {@code kucoinClient()} provide {@code kucoinClient}, {@code isEnabled()} provides {@code enabled}
   */
  String name() default "";
}
