package com.flower.engine.runner;

import com.flower.anno.event.EventType;
import com.flower.conf.FlowId;
import com.flower.conf.PresetInjectedFields;
import com.flower.conf.StepInfoPrm;
import com.flower.conf.Transition;
import com.flower.engine.FlowImpl;
import com.flower.engine.runner.event.EventContext;
import com.flower.engine.runner.event.EventExceptionReporter;
import com.flower.engine.runner.event.EventFunctionContext;
import com.flower.engine.runner.event.EventFunctions;
import com.flower.engine.runner.event.EventParametersProvider;
import com.flower.engine.runner.event.EventProfileForFlowTypeCallContext;
import com.flower.engine.runner.event.EventRunUtil;
import com.flower.engine.runner.event.EventRunner;
import com.flower.engine.runner.step.InternalTransition;
import com.flower.engine.runner.step.StepCallContext;
import com.flower.engine.runner.step.StepStart;
import com.flower.engine.runner.state.Injector;
import com.flower.engine.runner.state.StateAccessConfig;
import com.flower.eventbus.FlowEventBus;
import com.google.common.base.Preconditions;
import com.flower.utilities.FuturesTool;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import javax.annotation.Nullable;

import org.apache.commons.lang3.tuple.Pair;
import java.util.concurrent.Executor;

public class FlowCallContext implements EventRunner {
  final Map<String, StepCallContext> stepCalls;
  final Map<Class<?>, EventProfileForFlowTypeCallContext> eventContexts;
  // final
  final String firstStepName;

  final String flowName;
  final Class<?> flowType;
  final boolean acyclic;
  final ScheduledExecutorService scheduler;
  /** Whether any function of this Flow type takes an @EventBus parameter. */
  final boolean usesEventBus;
  final StateAccessConfig flowStateAccessConfig;
  /** Fills the Flow state's INJECTED fields. */
  final Injector flowInjector;
  /** The engine's current PresetInjectedFields policy. */
  final Supplier<PresetInjectedFields> presetInjectedFields;
  final EventExceptionReporter eventExceptionReporter;
  /** Executor for stages that call user functions, see SchedulerAffineExecutor. */
  final Executor functionExecutor;

  public FlowCallContext(
      String flowName,
      Class<?> flowType,
      boolean acyclic,
      Map<String, StepCallContext> stepCalls,
      String firstStepName,
      Map<Class<?>, EventProfileForFlowTypeCallContext> eventContexts,
      StateAccessConfig flowStateAccessConfig,
      Injector flowInjector,
      Supplier<PresetInjectedFields> presetInjectedFields,
      EventExceptionReporter eventExceptionReporter,
      Executor functionExecutor,
      ScheduledExecutorService scheduler) {
    this.flowName = flowName;
    this.flowInjector = flowInjector;
    this.presetInjectedFields = presetInjectedFields;
    this.acyclic = acyclic;
    this.functionExecutor = functionExecutor;
    this.eventExceptionReporter = eventExceptionReporter;
    this.flowStateAccessConfig = flowStateAccessConfig;
    this.flowType = flowType;
    this.stepCalls = stepCalls;
    this.firstStepName = firstStepName;
    this.eventContexts = eventContexts;
    this.scheduler = scheduler;
    this.usesEventBus = stepCalls.values().stream().anyMatch(StepCallContext::usesEventBus);
    if (!stepCalls.containsKey(firstStepName))
      throw new IllegalStateException(
          String.format(
              "Fatal: firstStepName is not contained in steps: flow[%s] step [%s]",
              flowName, firstStepName));
  }

  <T> FlowImpl<T> createFlow(FlowId id, T flowState)
      throws IllegalAccessException, InstantiationException, InvocationTargetException {
    return createFlow(id, flowState, Map.of(), firstStepName, false);
  }

  /**
   * Creates a Flow instance at {@code currentStep}, with the given EventProfile states; EventProfiles not in
   * {@code givenEventProfileStates} get fresh instances.
   *
   * @param resumed whether the Flow is started with FlowResumer, see RuntimeStateSetupPrm.wasResumed()
   */
  <T> FlowImpl<T> createFlow(
      FlowId id,
      T flowState,
      Map<Class<?>, Object> givenEventProfileStates,
      String currentStep,
      boolean resumed)
      throws IllegalAccessException, InstantiationException, InvocationTargetException {
    PresetInjectedFields presetPolicy = presetInjectedFields.get();
    String flowDescription = String.format("Flow [%s]", flowName);
    flowInjector.inject(flowState, presetPolicy, flowDescription);
    flowStateAccessConfig.verifyInitializedOnCreation(flowState, flowDescription);

    Map<Class<?>, Object> eventProfileStates = new HashMap<>();
    for (EventProfileForFlowTypeCallContext eventContext : eventContexts.values()) {
      String eventProfileName = eventContext.getEventProfileName();
      Class<?> eventProfileContainerType = eventContext.getEventProfileContainerType();

      Object givenState = givenEventProfileStates.get(eventProfileContainerType);
      Object eventProfileState =
          givenState != null
              ? givenState
              : newEventProfileState(eventProfileContainerType, eventContext.getStateFactory());
      eventProfileStates.put(eventProfileContainerType, eventProfileState);
      String eventProfileDescription = String.format("EventProfile [%s]", eventProfileName);
      eventContext.getInjector().inject(eventProfileState, presetPolicy, eventProfileDescription);
      eventContext
          .getEventProfileStateAccessConfig()
          .verifyInitializedOnCreation(eventProfileState, eventProfileDescription);
    }

    return new FlowImpl<>(
        id,
        flowName,
        flowType,
        Optional.empty(),
        currentStep,
        flowState,
        eventProfileStates,
        usesEventBus ? new FlowEventBus(scheduler) : null,
        resumed);
  }

  /**
   * Creates an EventProfile's state for a new Flow: with {@code stateFactory} if given, otherwise with the
   * EventProfile's no-arg constructor, which may be private.
   *
   * @throws IllegalStateException if the factory fails or returns null or another class, or there's no factory
   *     and no no-arg constructor, or the constructor fails; the cause is the original exception
   */
  public static Object newEventProfileState(
      Class<?> eventProfileContainerType, @Nullable Supplier<?> stateFactory) {
    if (stateFactory != null) {
      Object state;
      try {
        state = stateFactory.get();
      } catch (RuntimeException e) {
        throw new IllegalStateException(
            String.format("State factory of EventProfile [%s] failed", eventProfileContainerType.getName()), e);
      }
      // States are keyed by EventProfile class, so a subclass instance would be looked up under the wrong key
      if (state == null || state.getClass() != eventProfileContainerType) {
        throw new IllegalStateException(
            String.format(
                "State factory of EventProfile [%s] must return an instance of exactly that class, returned [%s]",
                eventProfileContainerType.getName(), state == null ? null : state.getClass().getName()));
      }
      return state;
    }
    Constructor<?> constructor;
    try {
      constructor = eventProfileContainerType.getDeclaredConstructor();
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(
          String.format(
              "EventProfile [%s] needs a no-arg constructor (it may be private), or a state factory",
              eventProfileContainerType.getName()),
          e);
    }
    try {
      constructor.setAccessible(true);
      return constructor.newInstance();
    } catch (InvocationTargetException e) {
      throw new IllegalStateException(
          String.format("No-arg constructor of EventProfile [%s] failed", eventProfileContainerType.getName()),
          e.getCause());
    } catch (ReflectiveOperationException | RuntimeException e) {
      throw new IllegalStateException(
          String.format("Can't create EventProfile [%s]", eventProfileContainerType.getName()), e);
    }
  }


  @Override
  public CompletableFuture<Void> runEvents(
      EventType eventType,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      @Nullable Transition transition,
      @Nullable Throwable flowException) {
    List<List<EventFunctionContext>> eventFunctionsByProfile = new ArrayList<>();

    for (Map.Entry<Class<?>, EventProfileForFlowTypeCallContext> entry : eventContexts.entrySet()) {
      Class<?> profileNameType = entry.getKey();
      EventProfileForFlowTypeCallContext callContext = entry.getValue();
      Object eventProfileState =
          Preconditions.checkNotNull(eventContext.getEventProfileStates().get(profileNameType));

      EventFunctions eventFunctions = callContext.getFunctionsForEventType(eventType);
      if (eventFunctions != null)
        eventFunctionsByProfile.add(
            eventFunctions.getFunctions(
                eventContext.getFlowState(), eventProfileState, callContext.getEventProfileName()));
    }

    return EventRunUtil.runEvents(
        eventFunctionsByProfile,
        eventParametersProvider,
        eventType,
        transition,
        flowException,
        scheduler,
        eventExceptionReporter,
        functionExecutor);
  }

  <T> Pair<FlowImpl<T>, CompletableFuture<InternalTransition>> runFirstStep(FlowImpl<T> flow) {
    return Pair.of(
        flow,
        FuturesTool.transformAsync(
            runEvents(EventType.BEFORE_FLOW, flow, flow, null, null),
            //important to context switch here, to untie the calling thread, initiating the flow execution.
            void_ -> enterStep(flow, firstStepName),
            scheduler));
  }

  /** Enters {@code stepName}: makes it the current Step, fires BEFORE_STEP, then runs its first iteration. */
  CompletableFuture<InternalTransition> enterStep(FlowImpl<?> flow, String stepName) {
    try {
      // TODO: some duplication here?
      flow.setCurrentStep(stepName);
      flow.setStepInfo(getStep(stepName).getStepInfo());
      return FuturesTool.transformAsync(
          runEvents(EventType.BEFORE_STEP, flow, flow, null, null),
          void_ -> runStep(flow, stepName),
          scheduler);
    } catch (Throwable t) {
      return CompletableFuture.failedFuture(t);
    }
  }

  StepCallContext getStep(String stepName) {
    return Preconditions.checkNotNull(stepCalls.get(stepName));
  }

  CompletableFuture<InternalTransition> runStep(FlowImpl<?> flow, String stepName) {
    return runStep(flow, stepName, StepStart.BEGINNING);
  }

  /**
   * Runs one iteration of {@code stepName}, from {@code start}: from its beginning (BEFORE_STEP_ITERATION),
   * or right after one of its Events up to AFTER_TRANSIT. Ends with AFTER_STEP_ITERATION.
   */
  CompletableFuture<InternalTransition> runStep(FlowImpl<?> flow, String stepName, StepStart start) {
    try {
      StepCallContext stepCallContext = getStep(stepName);
      EventType after = start.after();

      CompletableFuture<InternalTransition> iteration;
      if (after == EventType.AFTER_TRANSIT) {
        iteration = CompletableFuture.completedFuture(Preconditions.checkNotNull(start.transition()));
      } else {
        CompletableFuture<Void> beforeIteration =
            after == null
                ? runEvents(EventType.BEFORE_STEP_ITERATION, flow, flow, null, null)
                : CompletableFuture.completedFuture(null);
        StepStart callStart = after == EventType.BEFORE_STEP_ITERATION ? StepStart.BEGINNING : start;
        iteration =
            FuturesTool.transformAsync(
                beforeIteration,
                void_ -> stepCallContext.call(
                        flow.getId(),
                        flow.getState(),
                        callStart,
                        this,
                        flow,
                        flow,
                        flow.getEventBus(),
                        flow.getRuntimeStateSetup(),
                        functionExecutor),
                scheduler);
      }

      return FuturesTool.transformAsync(
          iteration,
          t ->
              FuturesTool.transform(
                  runEvents(EventType.AFTER_STEP_ITERATION, flow, flow, t, null),
                  void_ -> t,
                  scheduler),
          scheduler);
    } catch (Throwable t) {
      return CompletableFuture.failedFuture(t);
    }
  }
}
