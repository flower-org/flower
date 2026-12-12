package com.flower.engine.function;

/**
 * Type of a parameter as <b>injected</b> at call time, i.e. after Call and transit overrides are
 * applied. Determines how {@code FunctionCallUtil} resolves the parameter's value.
 *
 * <p>Not to be confused with {@link com.flower.engine.configuration.FunctionParameterType}, which is
 * the type as declared on a function.
 */
public enum ParameterType {
  // Common
  IN,
  OUT,
  IN_OUT,
  EXEC,
  EVENT_BUS, // Special object - per Flow instance FlowEventBus, resolved at call time
  RUNTIME_STATE_SETUP, // Special object - per Flow execution conf.RuntimeStateSetupPrm, resolved at call time

  // ======= BEGIN Exec-specific =======
  CHILD_FLOW_FACTORY_REF, // Special object FlowTypeFactory
  FLOW_REPO,
  // FLOW_TYPE_REF, //isn't that the same as CHILD_FLOW_FACTORY_REF?
  // ======= END Exec-specific =======

  // ======= BEGIN Transit-specific =======
  TRANSIT_IN_RET,
  TRANSIT_IN_RET_OR_EXCEPTION, // one of: either return value from exec or an exception that was
  // thrown
  // ======= END Transit-specific =======

  // ======= BEGIN Transit and StepAndTransit-specific =======
  STEP_REF, // Special object conf.StepRefPrm
  TERMINAL, // Special object conf.StepRefPrm
  // ======= END Transit and StepAndTransit-specific =======

  // ======= BEGIN Event-specific =======
  IN_FROM_FLOW,

  FLOW_INFO,
  STEP_INFO,
  // TRANSITIONER_INFO, same as step info
  TRANSITION_INFO, // Transition that a transitioner has returned
  EVENT_INFO, // , // In case an event function is bound to multiple events, defines EventType
  FLOW_EXCEPTION,
  FLOW_STATE, // FINALIZER only: the Flow's state object
  EVENT_PROFILE_STATES // FINALIZER only: all EventProfile states by class

  // RUNNING_TIME_STATS
  // ======= END Event-specific =======
}
