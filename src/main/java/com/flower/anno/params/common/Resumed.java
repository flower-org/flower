package com.flower.anno.params.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Flow resumed flag parameter.
 *
 * <p>Get hold of the resumed flag of the current Flow instance: set if the Flow was started with
 * {@code FlowResumer.resume}, so its runtime (non-persisted) state has to be restored. Restore it
 * with {@code restore(...)}, which runs once, doesn't block, and clears the flag only if it succeeds. See
 * {@link com.flower.conf.ResumedPrm}.
 *
 * <p>Can be used in Step, Transit and StepAndTransit functions (and GlobalFunctions called from
 * them), but not in Event functions: EventProfiles don't share the Flow's flag.
 *
 * <p>Parameter must be of type com.flower.conf.ResumedPrm
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER})
public @interface Resumed {
  /**
   * Function parameter name. Recommended to specify explicitly, since parameter names via
   * reflection look like (arg0, arg1, arg2, ...) in release builds. If not specified, reflection
   * will be used to get a corresponding parameter name.
   *
   * @return Parameter name
   */
  String name() default "";
}
