package com.flower.engine.runner.parameters.comparison.context;

import com.flower.engine.configuration.FlowGenericParametersRecord;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;

/** Flow field injected into */
// what's the difference between this and CallFunctionArgumentToGlobalFunctionContext???
// the difference is that there is no method depicting call for GlobalTransitioner
public class InFlowFieldToStepsGlobalTransitionerContext implements GenericComparisonContext {
  public final FlowGenericParametersRecord fromFlowRecord;
  public final Class<?> fromFlowFieldFlowType;
  /** The Function the value comes from, for a return value; null for a Flow field */
  @Nullable public final Method fromFunction;

  public final Class<?> fromStepFunctionFlowType;

  public final Method toGlobalFunction;

  public InFlowFieldToStepsGlobalTransitionerContext(
      FlowGenericParametersRecord fromFlowRecord,
      Class<?> fromFlowFieldFlowType,
      @Nullable Method fromFunction,
      Class<?> fromStepFunctionFlowType,
      Method toGlobalFunction) {
    this.fromFlowRecord = fromFlowRecord;
    this.fromFlowFieldFlowType = fromFlowFieldFlowType;
    this.fromFunction = fromFunction;
    this.fromStepFunctionFlowType = fromStepFunctionFlowType;
    this.toGlobalFunction = toGlobalFunction;
  }

  @Override
  public boolean isAssignableVariable(
      TypeVariable fromFlowFieldType, TypeVariable toGlobalTransitionerParameterType) {
    // 2. Global function variable type should be able to assume the type imposed by Flow Field
    // type.
    // Therefore, each of global function type bounds must be assignable from at least one of Flow
    // Field type bounds.
    // Flow Field type >= Global function type
    // In the context of the call, global function's TypeVariable assumes the top level Flow representation of
    // Field type: provisionally while its bounds are checked (see ProvisionalAssignments), then recorded
    Type flowFieldVariableTopLevelType =
        fromFlowRecord.toFlowScope(fromFlowFieldType, fromFunction, fromFlowFieldFlowType);
    if (provisionalAssignments.check(
        toGlobalTransitionerParameterType,
        flowFieldVariableTopLevelType,
        () ->
            InCallFunctionArgumentToGlobalFunctionContext.eachBoundIsAssignableFromAtLeastOneBound(
                fromFlowFieldType, toGlobalTransitionerParameterType, this, boundChecksInProgress))) {
      assumedTypes.add(
          new GlobalFunctionAssumedType(
              toGlobalTransitionerParameterType.getName(), flowFieldVariableTopLevelType));
      return true;
    }

    return false;
  }

  @Override
  public boolean isAssignableFromVariableToMaterialized(
      TypeVariable fromFlowFieldType, Type toGlobalTransitionerParameterType) {
    // We check if non-variable global function type is assignable from one of Flow Field type's
    // bounds.
    // Since GlobalFunction type is non-variable, there is no type assumption/reversing and this
    // comparison is regular.
    return InCallFunctionArgumentToGlobalFunctionContext
        .typeIsAssignableFromAtLeastOneBoundOfTypeVariable(
            fromFlowFieldType, toGlobalTransitionerParameterType, this, boundChecksInProgress);

    // Since global function type is non-variable, there is no related type assumption.
  }

  @Override
  public boolean isAssignableMaterializedToVariable(
      Type fromFlowFieldType, TypeVariable toGlobalTransitionerParameterType) {
    // Global function variable type should be able to assume the type imposed by Flow Field type.
    // Therefore, all global function type bounds must be assignable FROM Flow Field type.
    // Flow field type >= Global function type
    // In the context of the call, global function's TypeVariable assumes the given FlowField type, in the top level
    // Flow's scope (as for a TypeVariable, see isAssignableVariable): provisionally while its bounds are checked,
    // then recorded
    Type flowFieldTopLevelType = fromFlowRecord.toFlowScope(fromFlowFieldType, fromFunction, fromFlowFieldFlowType);
    boolean result =
        provisionalAssignments.check(
            toGlobalTransitionerParameterType,
            flowFieldTopLevelType,
            () ->
                InCallFunctionArgumentToGlobalFunctionContext.typeIsAssignableToAllBoundsOfTypeVariable(
                    fromFlowFieldType, toGlobalTransitionerParameterType, this, boundChecksInProgress));
    if (result) {
      assumedTypes.add(
          new GlobalFunctionAssumedType(toGlobalTransitionerParameterType.getName(), flowFieldTopLevelType));
    }
    return result;
  }

  private final List<GlobalFunctionAssumedType> assumedTypes = new ArrayList<>();
  /** See InCallFunctionArgumentToGlobalFunctionContext.boundChecksInProgress. */
  private final Set<List<Object>> boundChecksInProgress = new HashSet<>();
  /** See ProvisionalAssignments. */
  private final ProvisionalAssignments provisionalAssignments = new ProvisionalAssignments();

  @Override
  public List<GlobalFunctionAssumedType> getAssumedTypes() {
    return Collections.unmodifiableList(assumedTypes);
  }

  @Override
  public void dropAssumedTypesSince(int mark) {
    assumedTypes.subList(mark, assumedTypes.size()).clear();
  }
}
