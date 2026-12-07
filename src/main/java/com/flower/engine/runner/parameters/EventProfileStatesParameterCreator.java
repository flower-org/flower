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
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import org.apache.commons.lang3.tuple.Pair;

/**
 * Creates {@code @EventProfileStates} parameters: a {@code Map<Class<?>, Object>}. The parameter type, generic
 * arguments included, must be able to hold it: e.g. {@code Map<Class<?>, Object>}, {@code Map<?, ?>} or raw
 * {@code Map}, but not {@code Map<String, Integer>}.
 */
public class EventProfileStatesParameterCreator extends FixedTypeParameterCreator {
  static final TypeToken<Map<Class<?>, Object>> VALUE_TYPE = new TypeToken<Map<Class<?>, Object>>() {};

  EventProfileStatesParameterCreator() {
    super(ParameterType.EVENT_PROFILE_STATES, Map.class, null);
  }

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
    checkHoldsValue(baseParameter, flowTypeRecord, functionOrCallName);
    if (parameterOverrideFromCall != null) {
      // Checked here, not by the shared fixed-type check, which compares exact (non-generic) types
      if (!baseParameter.name.equals(parameterOverrideFromCall.name)) {
        throw new IllegalStateException(
            String.format(
                "Function override parameter name mismatch. Base parameter name: [%s] Call parameter name: [%s] Flow: [%s] Function/Call: [%s]",
                baseParameter.name,
                parameterOverrideFromCall.name,
                flowTypeRecord.flowTypeName,
                functionOrCallName));
      }
      if (parameterOverrideFromCall.type != FunctionParameterType.EVENT_PROFILE_STATES) {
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
      checkHoldsValue(parameterOverrideFromCall, flowTypeRecord, functionOrCallName);
    }
    return super.createParameter(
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

  static void checkHoldsValue(
      FunctionParameterRecord parameter, FlowTypeRecord flowTypeRecord, String functionOrCallName) {
    Type type = parameter.genericParameterType;
    if (!VALUE_TYPE.isSubtypeOf(type)) {
      throw new IllegalStateException(
          String.format(
              "@EventProfileStates parameter type must be able to hold a Map<Class<?>, Object>, e.g. Map<Class<?>, Object> or Map<?, ?>. Parameter [%s] type [%s] Flow [%s] Function/Call [%s]",
              parameter.name, type, flowTypeRecord.flowTypeName, functionOrCallName));
    }
  }
}
