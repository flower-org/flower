package com.flower.engine.runner.step;

import com.flower.anno.event.EventType;
import com.flower.conf.FactoryOfFlowTypeFactories;
import com.flower.conf.FlowId;
import com.flower.conf.RuntimeStateSetupPrm;
import com.flower.conf.StepInfoPrm;
import com.flower.engine.function.ParameterType;
import com.flower.engine.runner.callfunc.FunctionCallContext;
import com.flower.engine.runner.callfunc.FunctionCallUtil;
import com.flower.engine.runner.callfunc.FunctionCallState;
import com.flower.engine.runner.event.EventContext;
import com.flower.engine.runner.event.EventParametersProvider;
import com.flower.engine.runner.event.EventRunner;
import com.flower.engine.runner.event.StepInfo;
import com.flower.engine.runner.state.ObjectStateAccess;
import com.flower.engine.runner.state.StateAccess;
import com.flower.engine.runner.state.StateAccessConfig;
import com.flower.eventbus.FlowEventBus;
import com.flower.utilities.FuturesTool;
import java.util.concurrent.CompletableFuture;
import org.apache.commons.lang3.tuple.Pair;

import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import java.util.concurrent.Executor;

public class StepContext implements StepCallContext {
  final FunctionCallContext stepFunctionCall;
  final FunctionCallContext transitFunctionCall;
  final List<InternalTransition> transitions;
  final List<Pair<String, String>> flowFactories;
  final List<Pair<String, String>> flowRepos;

  @Nullable final String stepReturnValueToFlowParameterName;
  final StateAccessConfig flowStateAccessConfig;
  final boolean isTransitionerCatching;
  final StepInfoPrm stepInfo;
  final String note;
  final StepParameterInitProfile stepParameterInitProfile;

  boolean isTransitionerCatching(FunctionCallContext transitFunctionCall) {
    return transitFunctionCall.functionParameters.stream()
        .anyMatch(
            prm ->
                prm.getFunctionParameterType().equals(ParameterType.TRANSIT_IN_RET_OR_EXCEPTION));
  }

  public StepContext(
      final FunctionCallContext stepFunctionCall,
      final FunctionCallContext transitFunctionCall,
      @Nullable String stepReturnValueToFlowParameterName,
      StateAccessConfig flowStateAccessConfig,
      String stepName,
      String transitName,
      List<InternalTransition> transitions,
      boolean isFirstStep,
      List<Pair<String, String>> flowFactories,
      List<Pair<String, String>> flowRepos,
      String note
  ) {
    this.stepFunctionCall = stepFunctionCall;
    this.transitFunctionCall = transitFunctionCall;
    this.stepReturnValueToFlowParameterName = stepReturnValueToFlowParameterName;
    this.flowStateAccessConfig = flowStateAccessConfig;
    this.isTransitionerCatching = isTransitionerCatching(transitFunctionCall);
    this.stepInfo = new StepInfo(stepName, transitName, isFirstStep, false);
    this.note = note;
    this.transitions = transitions;
    this.flowFactories = flowFactories;
    this.flowRepos = flowRepos;
    this.stepParameterInitProfile =
        new StepParameterInitProfile(
            stepFunctionCall, transitFunctionCall, stepReturnValueToFlowParameterName);
  }

  CompletableFuture<?> invokeStepFunction(
      FlowId flowId,
      StateAccess stateAccess,
      boolean fireBeforeExec,
      EventRunner eventRunner,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      @Nullable FlowEventBus eventBus,
      RuntimeStateSetupPrm runtimeStateSetup,
      Executor functionExecutor) {
    FunctionCallState stepCallState =
        FunctionCallState.forStep(
            flowId,
            stateAccess,
            stepReturnValueToFlowParameterName,
            eventBus,
            runtimeStateSetup);

    CompletableFuture<Void> beforeExec =
        fireBeforeExec
            ? eventRunner.runEvents(
                EventType.BEFORE_EXEC, eventContext, eventParametersProvider, null, null)
            : CompletableFuture.completedFuture(null);
    CompletableFuture<Object> stepResult =
        FuturesTool.transformAsync(
            beforeExec,
            void_ ->
                FuturesTool.callAsync(
                    () -> FunctionCallUtil.invokeStepFunction(stepCallState, stepFunctionCall)),
            functionExecutor);
    return FuturesTool.transformAsync(
        stepResult,
        ret ->
            FuturesTool.transform(
                eventRunner.runEvents(
                    EventType.AFTER_EXEC, eventContext, eventParametersProvider, null, null),
                void_ -> ret,
                functionExecutor),
        functionExecutor);
  }

  CompletableFuture<InternalTransition> invokeTransitFunction(
      StateAccess stateAccess,
      @Nullable Object stepFunctionReturnValue,
      boolean fireBeforeTransit,
      EventRunner eventRunner,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      @Nullable FlowEventBus eventBus,
      RuntimeStateSetupPrm runtimeStateSetup,
      Executor functionExecutor) {
    FunctionCallState callState =
        FunctionCallState.forTransit(
            stateAccess, stepFunctionReturnValue, eventBus, runtimeStateSetup);

    CompletableFuture<Void> beforeTransit =
        fireBeforeTransit
            ? eventRunner.runEvents(
                EventType.BEFORE_TRANSIT, eventContext, eventParametersProvider, null, null)
            : CompletableFuture.completedFuture(null);
    CompletableFuture<InternalTransition> transitResult =
        FuturesTool.transformAsync(
            beforeTransit,
            void_ ->
                FuturesTool.callAsync(
                    () -> FunctionCallUtil.invokeTransitFunction(callState, transitFunctionCall)),
            functionExecutor);
    return FuturesTool.transformAsync(
        transitResult,
        transition ->
            FuturesTool.transform(
                eventRunner.runEvents(
                    EventType.AFTER_TRANSIT,
                    eventContext,
                    eventParametersProvider,
                    transition,
                    null),
                void_ -> transition,
                functionExecutor),
        functionExecutor);
  }

  CompletableFuture<InternalTransition> invokeTransitFunctionOnException(
      StateAccess stateAccess,
      Throwable t,
      boolean fireAfterExec,
      boolean fireBeforeTransit,
      EventRunner eventRunner,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      @Nullable FlowEventBus eventBus,
      RuntimeStateSetupPrm runtimeStateSetup,
      Executor functionExecutor) {
    if (isTransitionerCatching) {
      FunctionCallState callState =
          FunctionCallState.forTransitOnException(
              stateAccess, t, eventBus, runtimeStateSetup);

      CompletableFuture<Void> afterExec =
          fireAfterExec
              ? eventRunner.runEvents(
                  EventType.AFTER_EXEC, eventContext, eventParametersProvider, null, null)
              : CompletableFuture.completedFuture(null);
      CompletableFuture<Void> beforeTransit =
          FuturesTool.transformAsync(
              afterExec,
              void_ ->
                  fireBeforeTransit
                      ? eventRunner.runEvents(
                          EventType.BEFORE_TRANSIT, eventContext, eventParametersProvider, null, null)
                      : CompletableFuture.completedFuture(null),
              functionExecutor);
      CompletableFuture<InternalTransition> transitResult =
          FuturesTool.transformAsync(
              beforeTransit,
              void_ ->
                  FuturesTool.callAsync(
                      () ->
                          FunctionCallUtil.invokeTransitFunction(callState, transitFunctionCall)),
              functionExecutor);
      return FuturesTool.transformAsync(
          transitResult,
          transition ->
              FuturesTool.transform(
                  eventRunner.runEvents(
                      EventType.AFTER_TRANSIT,
                      eventContext,
                      eventParametersProvider,
                      transition,
                      null),
                  void_ -> transition,
                  functionExecutor),
          functionExecutor);
    } else return CompletableFuture.failedFuture(t);
  }

  @Override
  public StepInfoPrm getStepInfo() {
    return stepInfo;
  }

  @Override
  public String getNote() {
    return note;
  }

  @Override
  public Set<String> getStateReads() {
    return StepCallContext.stateFields(List.of(stepFunctionCall, transitFunctionCall), false);
  }

  @Override
  public Set<String> getStateWrites() {
    Set<String> writes = StepCallContext.stateFields(List.of(stepFunctionCall, transitFunctionCall), true);
    if (stepReturnValueToFlowParameterName != null) {
      writes.add(stepReturnValueToFlowParameterName);
    }
    return writes;
  }

  @Override
  public List<InternalTransition> getTransitions() {
    return transitions;
  }

  @Override
  public List<Pair<String, String>> getFlowFactories() { return flowFactories; }

  @Override
  public List<FactoryOfFlowTypeFactories<?>> getChildFlowFactories() {
    return StepCallContext.childFlowFactories(List.of(stepFunctionCall, transitFunctionCall));
  }

  @Override
  public List<Pair<String, String>> getFlowRepos() { return flowRepos; }

  static class RetValAndTransition {
    final Object value;
    final boolean useTransition;

    public RetValAndTransition(Object value, boolean useTransition) {
      this.value = value;
      this.useTransition = useTransition;
    }
  }

  public CompletableFuture<InternalTransition> call(
      FlowId flowId,
      Object flowState,
      StepStart start,
      EventRunner eventRunner,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      @Nullable FlowEventBus eventBus,
      RuntimeStateSetupPrm runtimeStateSetup,
      Executor functionExecutor) {
    final ObjectStateAccess stateAccess = new ObjectStateAccess(flowState, flowStateAccessConfig);
    EventType after = start.after();

    // Started after the Step Function: straight to the Transit Function, with the given result
    if (after == EventType.AFTER_EXEC || after == EventType.BEFORE_TRANSIT) {
      boolean fireBeforeTransit = after == EventType.AFTER_EXEC;
      Throwable stepException = start.exception();
      if (stepException != null) {
        return invokeTransitFunctionOnException(
            stateAccess, stepException, false, fireBeforeTransit, eventRunner, eventContext,
            eventParametersProvider, eventBus, runtimeStateSetup, functionExecutor);
      }
      return invokeTransitFunction(
          stateAccess, start.returnValue(), fireBeforeTransit, eventRunner, eventContext,
          eventParametersProvider, eventBus, runtimeStateSetup, functionExecutor);
    }
    if (after != null && after != EventType.BEFORE_EXEC) {
      throw new IllegalStateException("A Step iteration can't start after " + after + " here");
    }
    boolean fireBeforeExec = after == null;

    // 1) Call executor - step function
    CompletableFuture<RetValAndTransition> retValAndTransitionFuture =
        FuturesTool.catchingAsync(
            FuturesTool.transform(
                invokeStepFunction(
                    flowId, stateAccess, fireBeforeExec, eventRunner, eventContext, eventParametersProvider,
                    eventBus, runtimeStateSetup, functionExecutor),
                stepFunctionReturnValue -> new RetValAndTransition(stepFunctionReturnValue, false),
                functionExecutor),
            Throwable.class,
            t ->
                FuturesTool.transform(
                    invokeTransitFunctionOnException(
                        stateAccess, t, true, true, eventRunner, eventContext, eventParametersProvider,
                        eventBus, runtimeStateSetup, functionExecutor),
                    transition -> new RetValAndTransition(transition, true),
                    functionExecutor),
            functionExecutor);
    return FuturesTool.transformAsync(
        retValAndTransitionFuture,
        retValAndTransition -> {
          if (retValAndTransition.useTransition) {
            return CompletableFuture.completedFuture(
                (InternalTransition) retValAndTransition.value);
          } else {
            return invokeTransitFunction(
                stateAccess,
                retValAndTransition.value,
                true,
                eventRunner,
                eventContext,
                eventParametersProvider,
                eventBus,
                runtimeStateSetup,
                functionExecutor);
          }
        },
        functionExecutor);
  }

  @Override
  public boolean catchesStepExceptions() {
    return isTransitionerCatching;
  }

  @Override
  public boolean usesEventBus() {
    return stepFunctionCall.hasParameterOfType(ParameterType.EVENT_BUS)
        || transitFunctionCall.hasParameterOfType(ParameterType.EVENT_BUS);
  }

  @Override
  public StepParameterInitProfile stepParameterInitProfile() {
    return stepParameterInitProfile;
  }
}
