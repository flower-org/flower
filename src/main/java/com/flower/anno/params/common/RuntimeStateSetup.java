package com.flower.anno.params.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Runtime state setup parameter: tracks, for the current execution of a Flow, which runtime (non-persisted) state
 * is set up, e.g. connections, subscriptions or caches.
 *
 * <p>Every execution starts with nothing set up, whether the Flow was started with {@code runFlow} or resumed with
 * {@code FlowResumer.resume}: in both cases, runtime state has to be established. Functions call {@code
 * ensure(setup)}, or {@code ensure(key, setup)} for independent parts of the runtime state, which runs each setup
 * once per execution, doesn't block, and retries after a failure. Dependencies between setups must be acyclic. See {@link
 * com.flower.conf.RuntimeStateSetupPrm}.
 *
 * <p>Can be used in Step, Transit and StepAndTransit functions (and GlobalFunctions called from them), but not in
 * Event functions: EventProfiles don't share the Flow's setup state.
 *
 * <p>Parameter must be of type com.flower.conf.RuntimeStateSetupPrm
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER})
public @interface RuntimeStateSetup {
  /**
   * Function parameter name. Recommended to specify explicitly, since parameter names via
   * reflection look like (arg0, arg1, arg2, ...) in release builds. If not specified, reflection
   * will be used to get a corresponding parameter name.
   *
   * @return Parameter name
   */
  String name() default "";
}
