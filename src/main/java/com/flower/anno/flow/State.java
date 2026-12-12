package com.flower.anno.flow;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Flow state field. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD})
public @interface State {
  /**
   * Flow state field name. If not specified, reflection will be used to get a corresponding
   * parameter name.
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
   * check, like final fields, and are verified non-null when the Flow starts (or the EventProfile instance is
   * created): if one is null, the Flow fails.
   *
   * <p>{@link Init#INITIALIZED} isn't needed for final fields and fields of primitive types, which are always
   * treated as initialized. Neither can be combined with @Nullable.
   *
   * @return how the state field is initialized on creation
   */
  Init init() default Init.NONE;
}
