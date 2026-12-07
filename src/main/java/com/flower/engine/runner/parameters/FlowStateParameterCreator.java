package com.flower.engine.runner.parameters;

import com.flower.engine.configuration.FlowTypeRecord;
import com.flower.engine.configuration.FunctionParameterRecord;
import com.flower.engine.configuration.FunctionParameterType;
import com.flower.engine.configuration.FunctionReturnValueRecord;
import com.flower.engine.configuration.TransitParameterOverrideRecord;
import com.flower.engine.function.ParameterType;
import com.flower.engine.runner.state.StateAccessConfig;
import com.flower.engine.runner.step.InternalTransition;
import com.google.common.reflect.TypeToken;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import javax.annotation.Nullable;
import org.apache.commons.lang3.tuple.Pair;

/**
 * Creates {@code @FlowState} parameters: the Flow's state object. The parameter type, generic arguments
 * included, must be able to hold the Flow's type: the Flow's type or one of its supertypes, checked for each
 * Flow type the Event Function is bound to.
 *
 * <p>An {@code @EventCall} may declare the Global Function's type or a narrower one (e.g. {@code MyFlow} for the
 * function's {@code Object}), not a wider one; and it must still be able to hold the Flow.
 */
public class FlowStateParameterCreator extends ParameterCreator {
  @Override
  public ParameterCreationResult createParameter(
      FlowTypeRecord flowTypeRecord,
      @Nullable Class<?> functionFlowType,
      @Nullable Method functionOrCallMethod,
      String functionOrCallName,
      @Nullable Method stepFunctionMethodForTransitionerReference,
      @Nullable FunctionReturnValueRecord stepFunctionReturnValue,
      @Nullable Method globalFunctionMethod,
      FunctionParameterRecord baseParameter,
      StateAccessConfig stateAccess,
      @Nullable FunctionParameterRecord parameterOverrideFromCall,
      @Nullable TransitParameterOverrideRecord transitParameterOverride,
      @Nullable Type genericInRetType,
      List<InternalTransition> stepRefPrms,
      List<Pair<String, String>> flowFactories,
      List<Pair<String, String>> flowRepos) {
    checkHoldsFlow(baseParameter, flowTypeRecord, functionOrCallName);
    if (parameterOverrideFromCall != null) {
      if (!baseParameter.name.equals(parameterOverrideFromCall.name)) {
        throw new IllegalStateException(
            String.format(
                "Function override parameter name mismatch. Base parameter name: [%s] Call parameter name: [%s] Flow: [%s] Function/Call: [%s]",
                baseParameter.name,
                parameterOverrideFromCall.name,
                flowTypeRecord.flowTypeName,
                functionOrCallName));
      }
      if (parameterOverrideFromCall.type != FunctionParameterType.FLOW_STATE) {
        throw new IllegalStateException(
            String.format(
                "Function override parameter Flower Type is incompatible. Base parameter name: [%s] type [%s] Call parameter name: [%s] type [%s] Flow: [%s] Function/Call: [%s]",
                baseParameter.name,
                baseParameter.type,
                parameterOverrideFromCall.name,
                parameterOverrideFromCall.type,
                flowTypeRecord.flowTypeName,
                functionOrCallName));
      }
      checkHoldsFlow(parameterOverrideFromCall, flowTypeRecord, functionOrCallName);
      // The Call may narrow the Global Function's type, not widen it
      if (!TypeToken.of(parameterOverrideFromCall.genericParameterType)
          .isSubtypeOf(baseParameter.genericParameterType)) {
        throw new IllegalStateException(
            String.format(
                "@FlowState Call parameter type must be the Global Function's parameter type or a subtype. Base parameter [%s] type [%s] Call parameter [%s] type [%s] Flow [%s] Function/Call [%s]",
                baseParameter.name,
                baseParameter.genericParameterType,
                parameterOverrideFromCall.name,
                parameterOverrideFromCall.genericParameterType,
                flowTypeRecord.flowTypeName,
                functionOrCallName));
      }
    }

    // The Call parameter is validated above; the rest (e.g. transit overrides) is common to fixed-type parameters
    return new FixedTypeParameterCreator(ParameterType.FLOW_STATE, rawType(baseParameter.genericParameterType), null)
        .createParameter(
            flowTypeRecord,
            functionFlowType,
            functionOrCallMethod,
            functionOrCallName,
            stepFunctionMethodForTransitionerReference,
            stepFunctionReturnValue,
            globalFunctionMethod,
            baseParameter,
            stateAccess,
            null,
            transitParameterOverride,
            genericInRetType,
            stepRefPrms,
            flowFactories,
            flowRepos);
  }

  static Type rawType(Type type) {
    return type instanceof ParameterizedType ? ((ParameterizedType) type).getRawType() : type;
  }

  static void checkHoldsFlow(
      FunctionParameterRecord parameter, FlowTypeRecord flowTypeRecord, String functionOrCallName) {
    Type type = parameter.genericParameterType;
    if (!TypeToken.of(flowTypeRecord.flowType).isSubtypeOf(type)) {
      throw new IllegalStateException(
          String.format(
              "@FlowState parameter type must be the Flow's type or one of its supertypes. Parameter [%s] type [%s] Flow [%s] type [%s] Function/Call [%s]",
              parameter.name,
              type,
              flowTypeRecord.flowTypeName,
              flowTypeRecord.flowType.getName(),
              functionOrCallName));
    }
  }
}
