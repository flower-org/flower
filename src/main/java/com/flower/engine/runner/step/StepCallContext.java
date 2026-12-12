package com.flower.engine.runner.step;

import com.flower.conf.FactoryOfFlowTypeFactories;
import com.flower.conf.FlowId;
import com.flower.conf.RuntimeStateSetupPrm;
import com.flower.conf.StepInfoPrm;
import com.flower.engine.function.FunctionCallParameter;
import com.flower.engine.function.ParameterType;
import com.flower.engine.runner.callfunc.FunctionCallContext;
import com.flower.engine.runner.event.EventContext;
import com.flower.engine.runner.event.EventParametersProvider;
import com.flower.engine.runner.event.EventRunner;
import com.flower.eventbus.FlowEventBus;
import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import org.apache.commons.lang3.tuple.Pair;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import java.util.concurrent.Executor;

public interface StepCallContext {
  StepInfoPrm getStepInfo();

  /** @return the Step's note for diagrams, empty if none */
  String getNote();

  /** @return State fields read by the Step's functions (@In, @InOut), in declaration order */
  Set<String> getStateReads();

  /** @return State fields written by the Step's functions (@Out, @InOut, returnTo), in declaration order */
  Set<String> getStateWrites();

  static Set<String> stateFields(List<FunctionCallContext> functionCalls, boolean writes) {
    Set<String> fields = new LinkedHashSet<>();
    for (FunctionCallContext functionCall : functionCalls) {
      for (FunctionCallParameter parameter : functionCall.functionParameters) {
        ParameterType type = parameter.getFunctionParameterType();
        boolean matches = type == ParameterType.IN_OUT || type == (writes ? ParameterType.OUT : ParameterType.IN);
        if (matches && parameter.getStateFieldName() != null) {
          fields.add(parameter.getStateFieldName());
        }
      }
    }
    return fields;
  }

  List<InternalTransition> getTransitions();

  List<Pair<String, String>> getFlowFactories();

  List<FactoryOfFlowTypeFactories<?>> getChildFlowFactories();

  static List<FactoryOfFlowTypeFactories<?>> childFlowFactories(
      List<FunctionCallContext> functionCalls) {
    List<FactoryOfFlowTypeFactories<?>> factories = new ArrayList<>();
    for (FunctionCallContext functionCall : functionCalls) {
      for (FunctionCallParameter parameter : functionCall.functionParameters) {
        if (parameter.getFunctionParameterType() == ParameterType.CHILD_FLOW_FACTORY_REF) {
          factories.add(
              (FactoryOfFlowTypeFactories<?>)
                  Preconditions.checkNotNull(parameter.getSpecialObject()));
        }
      }
    }
    return factories;
  }

  List<Pair<String, String>> getFlowRepos();

  /**
   * Runs one iteration of the Step, from {@code start}: from its beginning ({@code BEFORE_EXEC}), or
   * right after {@code BEFORE_EXEC}, {@code AFTER_EXEC} or {@code BEFORE_TRANSIT}.
   * {@code BEFORE_STEP_ITERATION} / {@code AFTER_STEP_ITERATION} are not part of it.
   */
  CompletableFuture<InternalTransition> call(
      FlowId flowId,
      Object flowState,
      StepStart start,
      EventRunner eventRunner,
      EventContext eventContext,
      EventParametersProvider eventParametersProvider,
      @Nullable FlowEventBus eventBus,
      RuntimeStateSetupPrm runtimeStateSetup,
      Executor functionExecutor);

  StepParameterInitProfile stepParameterInitProfile();

  /** @return whether the Transit Function catches the Step Function's exceptions (@InRetOrException) */
  boolean catchesStepExceptions();

  /** @return whether any function of this step takes an @EventBus parameter */
  boolean usesEventBus();
}
