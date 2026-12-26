package com.flower.engine.runner;

import com.flower.anno.event.EventType;
import com.flower.conf.FlowId;
import com.flower.conf.FlowResume;
import com.flower.conf.UnattachedEventProfileStates;
import com.flower.engine.runner.step.StepCallContext;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Checks that a {@link FlowResume} fits its FlowType: has exactly the data its start Event needs. */
final class ResumeValidator {
  private static final Set<EventType> WITHOUT_STEP =
      EnumSet.of(EventType.BEFORE_FLOW, EventType.AFTER_FLOW, EventType.FLOW_EXCEPTION);
  private static final Set<EventType> WITH_TRANSITION =
      EnumSet.of(EventType.AFTER_TRANSIT, EventType.AFTER_STEP_ITERATION, EventType.AFTER_STEP);

  private ResumeValidator() {}

  static void validate(
      FlowResume<?> resume,
      FlowId flowId,
      FlowCallContext flowCallContext,
      UnattachedEventProfileStates unattached) {
    EventType after = resume.afterEvent();
    String what = String.format("Flow [%s] FlowId [%s] after %s", flowCallContext.flowName, flowId, after);

    List<Class<?>> unattachedProfiles =
        unattachedProfiles(what, resume.eventProfileStates().keySet(), flowCallContext, unattached);

    String step = resume.step();
    StepCallContext stepCall = null;
    if (WITHOUT_STEP.contains(after)) {
      reject(what, step != null, "a step");
    } else {
      if (step == null) {
        throw new IllegalArgumentException(what + ": needs a step");
      }
      stepCall = flowCallContext.stepCalls.get(step);
      if (stepCall == null) {
        throw new IllegalArgumentException(String.format("%s: unknown step [%s]", what, step));
      }
    }

    boolean simpleStep = stepCall != null && stepCall.getStepInfo().isSimpleStep();
    boolean afterStepFunction = after == EventType.AFTER_EXEC || after == EventType.BEFORE_TRANSIT;

    // The Step Function's result, passed to its Transit Function
    if (afterStepFunction && !simpleStep) {
      if (resume.stepException() != null && !Objects.requireNonNull(stepCall).catchesStepExceptions()) {
        throw new IllegalArgumentException(
            String.format(
                "%s: the Transit Function of step [%s] doesn't catch exceptions (@InRetOrException), so it "
                    + "can't get a step exception",
                what, step));
      }
    } else {
      String reason = simpleStep ? " (a Simple Step has a Transition instead)" : "";
      reject(what, resume.hasStepReturnValue(), "a step return value" + reason);
      reject(what, resume.stepException() != null, "a step exception" + reason);
    }

    // The Transition decided by the Step iteration
    if (WITH_TRANSITION.contains(after) || (afterStepFunction && simpleStep)) {
      if (!resume.hasTransition()) {
        throw new IllegalArgumentException(what + ": needs a Transition (nextStep or terminal)");
      }
      String nextStep = resume.nextStep();
      if (nextStep != null && !flowCallContext.stepCalls.containsKey(nextStep)) {
        throw new IllegalArgumentException(String.format("%s: unknown next step [%s]", what, nextStep));
      }
      if (after == EventType.AFTER_STEP && Objects.equals(step, nextStep)) {
        throw new IllegalArgumentException(
            String.format(
                "%s: AFTER_STEP only fires when the Flow leaves a Step, but the Transition is to the same "
                    + "step [%s]; start after AFTER_STEP_ITERATION instead",
                what, step));
      }
    } else {
      reject(what, resume.hasTransition(), "a Transition");
    }

    if (after == EventType.FLOW_EXCEPTION) {
      if (resume.flowException() == null) {
        throw new IllegalArgumentException(what + ": needs a flow exception");
      }
    } else {
      reject(what, resume.flowException() != null, "a flow exception");
    }

    warnUnattached(what, unattachedProfiles);
  }

  /** Checks that given EventProfile states are of EventProfiles attached to the Flow, as {@code unattached} says. */
  static void validateEventProfiles(
      String what,
      Set<Class<?>> eventProfileTypes,
      FlowCallContext flowCallContext,
      UnattachedEventProfileStates unattached) {
    warnUnattached(what, unattachedProfiles(what, eventProfileTypes, flowCallContext, unattached));
  }

  private static List<Class<?>> unattachedProfiles(
      String what,
      Set<Class<?>> eventProfileTypes,
      FlowCallContext flowCallContext,
      UnattachedEventProfileStates unattached) {
    List<Class<?>> unattachedProfiles = new ArrayList<>();
    for (Class<?> eventProfileType : eventProfileTypes) {
      if (!flowCallContext.eventContexts.containsKey(eventProfileType)) {
        switch (unattached) {
          case FAIL:
            throw new IllegalArgumentException(unattachedMessage(what, eventProfileType));
          case WARN:
            unattachedProfiles.add(eventProfileType);
            break;
        }
      }
    }
    return unattachedProfiles;
  }

  private static void warnUnattached(String what, List<Class<?>> unattachedProfiles) {
    // Unused by createFlow, which only takes the states of attached EventProfiles
    for (Class<?> eventProfileType : unattachedProfiles) {
      UnattachedEventProfileStates.LOGGER.warning(
          unattachedMessage(what, eventProfileType) + "; its given state is dropped");
    }
  }

  private static String unattachedMessage(String what, Class<?> eventProfileType) {
    return String.format("%s: EventProfile [%s] is not attached to the Flow", what, eventProfileType.getName());
  }

  private static void reject(String what, boolean present, String data) {
    if (present) {
      throw new IllegalArgumentException(what + ": can't have " + data);
    }
  }
}
