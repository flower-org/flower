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
import com.flower.engine.runner.state.StateAccessConfig;
import com.flower.eventbus.FlowEventBus;
import com.flower.utilities.FuturesTool;
import java.util.concurrent.CompletableFuture;
import org.apache.commons.lang3.tuple.Pair;

import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import java.util.concurrent.Executor;

public class StepAndTransitContext implements StepCallContext {
  final FunctionCallContext stepAndTransitFunctionCall;

  final StateAccessConfig flowStateAccessConfig;

  final StepInfoPrm stepInfo;
  final String note;

  final List<InternalTransition> transitions;
  final List<Pair<String, String>> flowFactories;
  final List<Pair<String, String>> flowRepos;
  final StepParameterInitProfile stepParameterInitProfile;

  public StepAndTransitContext(
      FunctionCallContext stepAndTransitFunctionCall,
      StateAccessConfig flowStateAccessConfig,
      String stepName,
      List<InternalTransition> transitions,
      boolean isFirstStep,
      List<Pair<String, String>> flowFactories,
      List<Pair<String, String>> flowRepos,
      String note) {
    this.stepAndTransitFunctionCall = stepAndTransitFunctionCall;
    this.flowStateAccessConfig = flowStateAccessConfig;
    // exec is the same as transit
    this.stepInfo = new StepInfo(stepName, stepName, isFirstStep, true);
    this.note = note;
    this.transitions = transitions;
    this.flowFactories = flowFactories;
    this.flowRepos = flowRepos;

    this.stepParameterInitProfile = new StepParameterInitProfile(stepAndTransitFunctionCall);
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
    return StepCallContext.stateFields(List.of(stepAndTransitFunctionCall), false);
  }

  @Override
  public Set<String> getStateWrites() {
    return StepCallContext.stateFields(List.of(stepAndTransitFunctionCall), true);
  }

  @Override
  public List<InternalTransition> getTransitions() {
    return transitions;
  }

  @Override
  public List<Pair<String, String>> getFlowFactories() { return flowFactories; }

  @Override
  public List<FactoryOfFlowTypeFactories<?>> getChildFlowFactories() {
    return StepCallContext.childFlowFactories(List.of(stepAndTransitFunctionCall));
  }

  @Override
  public List<Pair<String, String>> getFlowRepos() { return flowRepos; }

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
    EventType after = start.after();

    CompletableFuture<InternalTransition> result;
    if (after == null || after == EventType.BEFORE_EXEC) {
      ObjectStateAccess stateAccess = new ObjectStateAccess(flowState, flowStateAccessConfig);
      FunctionCallState callState =
          FunctionCallState.forStepAndTransit(
              flowId, stateAccess, eventBus, runtimeStateSetup);

      CompletableFuture<Void> beforeExec =
          after == null
              ? eventRunner.runEvents(
                  EventType.BEFORE_EXEC, eventContext, eventParametersProvider, null, null)
              : CompletableFuture.completedFuture(null);
      CompletableFuture<InternalTransition> stepAndTransitResult =
          FuturesTool.transformAsync(
              beforeExec,
              void_ ->
                  FuturesTool.callAsync(
                      () ->
                          FunctionCallUtil.invokeTransitFunction(
                              callState, stepAndTransitFunctionCall)),
              functionExecutor);
      result =
          thenEvent(
              stepAndTransitResult, EventType.AFTER_EXEC, false, eventRunner, eventContext,
              eventParametersProvider, functionExecutor);
    } else if (after == EventType.AFTER_EXEC || after == EventType.BEFORE_TRANSIT) {
      // Started after the Function: its Transition is given
      InternalTransition transition = start.transition();
      if (transition == null) {
        throw new IllegalStateException("A Simple Step started after " + after + " needs its Transition");
      }
      result = CompletableFuture.completedFuture(transition);
    } else {
      throw new IllegalStateException("A Step iteration can't start after " + after + " here");
    }

    if (after != EventType.BEFORE_TRANSIT) {
      result =
          thenEvent(
              result, EventType.BEFORE_TRANSIT, false, eventRunner, eventContext, eventParametersProvider,
              functionExecutor);
    }
    return thenEvent(
        result, EventType.AFTER_TRANSIT, true, eventRunner, eventContext, eventParametersProvider,
        functionExecutor);
  }

  /** Runs {@code eventType} once {@code transition} completes, then completes with the same Transition. */
  static CompletableFuture<InternalTransition> thenEvent(
      CompletableFuture<InternalTransition> transition,
      EventType eventType,
      boolean withTransitionInfo,
      EventRunner eventRunner,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      Executor functionExecutor) {
    return FuturesTool.transformAsync(
        transition,
        ret ->
            FuturesTool.transform(
                eventRunner.runEvents(
                    eventType, eventContext, eventParametersProvider, withTransitionInfo ? ret : null, null),
                void_ -> ret,
                functionExecutor),
        functionExecutor);
  }

  @Override
  public boolean catchesStepExceptions() {
    return false;
  }

  @Override
  public boolean usesEventBus() {
    return stepAndTransitFunctionCall.hasParameterOfType(ParameterType.EVENT_BUS);
  }

  @Override
  public StepParameterInitProfile stepParameterInitProfile() {
    return stepParameterInitProfile;
  }
}
