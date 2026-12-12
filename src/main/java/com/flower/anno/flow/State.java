package com.flower.anno.flow;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Flow or EventProfile state field. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD})
public @interface State {
  /**
   * Logical state field name, used by Function parameter mappings and Dependency Injection.
   * Defaults to the Java field name.
   *
   * @return Flow state field name
   */
  String name() default "";

  /**
   * Whether the state field is constant. The corresponding state class field must be final.
   * Constant fields can't be used as Out and InOut parameters.
   *
   * @return True, if the state field is constant.
   */
  boolean isConst() default false;

  /**
   * How the state field is initialized when the Flow or EventProfile instance is created. {@link
   * Init#INITIALIZED} and {@link Init#INJECTED} fields are treated as initialized by Flower's null-safety
   * check, like final fields, and are verified non-null when the execution instance is created, after
   * dependency injection: if one is null, the Flow fails. Constructing a state object alone doesn't run this
   * verification.
   *
   * <p>{@link Init#INITIALIZED} isn't needed for final fields and fields of primitive types, which are always
   * treated as initialized. Neither initialization mode can be combined with {@code @Nullable}.
   *
   * <p>{@link Init#INJECTED} requires a non-static, non-final reference field. Its provider is bound at
   * registration; the engine fills it when execution starts, after constructors and field initializers.
   * Functions can read it but can't write it with {@code @Out}, {@code @InOut} or {@code returnTo}. See
   * {@link com.flower.anno.di.Inject} and {@link com.flower.conf.PresetInjectedFields}.
   *
   * @return how the state field is initialized on creation
   */
  Init init() default Init.NONE;
}
