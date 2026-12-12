package com.flower.engine.runner.parameters.comparison.context;

import com.flower.engine.configuration.FlowGenericParametersRecord;
import com.flower.engine.runner.parameters.comparison.TypeComparator;
import com.google.common.base.Preconditions;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Flow field injected into Global function parameter */
// what's the difference between this and FlowFieldToStepsGlobalTransitionerContext???
// the difference is that there is no method depicting call for GlobalTransitioner
public class InCallFunctionArgumentToGlobalFunctionContext implements GenericComparisonContext {
  public final FlowGenericParametersRecord fromFlowRecord;
  public final Method fromCallFunction;
  public final Class<?> fromCallFunctionFlowType;

  public final Method toGlobalFunction;

  public InCallFunctionArgumentToGlobalFunctionContext(
      FlowGenericParametersRecord fromFlowRecord,
      Method fromCallFunction,
      Class<?> fromCallFunctionFlowType,
      Method toGlobalFunction) {
    this.fromFlowRecord = fromFlowRecord;
    this.fromCallFunction = fromCallFunction;
    this.fromCallFunctionFlowType = fromCallFunctionFlowType;
    this.toGlobalFunction = toGlobalFunction;
  }

  @Override
  public boolean isAssignableVariable(
      TypeVariable fromCallFunctionParameterType, TypeVariable toGlobalFunctionParameterType) {
    // 1. We try to determine TypeVariable indexes in CallFunction and GlobalFunction declarations
    int callFunctionParameterIndex = -1;
    for (int i = 0; i < fromCallFunction.getTypeParameters().length; i++) {
      if (fromCallFunction.getTypeParameters()[i].equals(fromCallFunctionParameterType)) {
        callFunctionParameterIndex = i;
        break;
      }
    }

    int globalFunctionParameterIndex = -1;
    for (int i = 0; i < toGlobalFunction.getTypeParameters().length; i++) {
      if (toGlobalFunction.getTypeParameters()[i].equals(toGlobalFunctionParameterType)) {
        globalFunctionParameterIndex = i;
        break;
      }
    }

    if (globalFunctionParameterIndex != callFunctionParameterIndex
        || callFunctionParameterIndex == -1) {
      // 1.1 If indexes are not found or don't match, we consider this not assignable
      return false;
    }

    // 2. Global function variable type should be able to assume the type imposed by call function
    // type.
    // Therefore, each of global function type bounds must be assignable from at least one of call
    // function type bounds.
    // Call function type >= Global function type
    // In the context of the call, global function's TypeVariable assumes the top level Flow representation of
    // CallFunction type: provisionally while its bounds are checked (see ProvisionalAssignments), then recorded
    Type callFunctionVariableTopLevelType =
        Preconditions.checkNotNull(
            fromFlowRecord.getCorrespondingType(
                fromCallFunctionFlowType, fromCallFunctionParameterType.getName()));
    if (provisionalAssignments.check(
        toGlobalFunctionParameterType,
        callFunctionVariableTopLevelType,
        () ->
            eachBoundIsAssignableFromAtLeastOneBound(
                fromCallFunctionParameterType, toGlobalFunctionParameterType, this, boundChecksInProgress))) {
      assumedTypes.add(
          new GlobalFunctionAssumedType(
              toGlobalFunctionParameterType.getName(), callFunctionVariableTopLevelType));
      return true;
    }

    return false;
  }

  /**
   * Bound checks in progress, for recursive (F-bounded) type variables, e.g. {@code <T extends Comparable<T>>}:
   * checking String against T's bound Comparable<T> compares Comparable<String> to it, so String to T again. A check
   * reached again while it's being made is assumed to hold (coinductively), so it terminates; the outer check still
   * verifies the other bounds and records the assumption, and assumptions for a type variable must agree (e.g. a
   * Comparable<String> that isn't a String needs T to be both, and is rejected).
   */
  private final Set<List<Object>> boundChecksInProgress = new HashSet<>();

  /** See ProvisionalAssignments: stops recursive bounds whose candidates grow, which boundChecksInProgress can't. */
  private final ProvisionalAssignments provisionalAssignments = new ProvisionalAssignments();

  /** Runs {@code check}, unless the same check, identified by {@code key}, is in progress: then it holds. */
  static boolean guarded(Set<List<Object>> inProgress, List<Object> key, BooleanSupplier check) {
    if (!inProgress.add(key)) return true;
    try {
      return check.getAsBoolean();
    } finally {
      inProgress.remove(key);
    }
  }

  static boolean eachBoundIsAssignableFromAtLeastOneBound(
      TypeVariable fromAtLeastOneBound,
      TypeVariable eachBoundIsAssignable,
      GenericComparisonContext context,
      Set<List<Object>> inProgress) {
    return guarded(
        inProgress,
        List.of("eachBound", fromAtLeastOneBound, eachBoundIsAssignable),
        () -> {
          for (Type bound : eachBoundIsAssignable.getBounds()) {
            if (bound instanceof TypeVariable) {
              if (!eachBoundIsAssignableFromAtLeastOneBound(
                  fromAtLeastOneBound, (TypeVariable) bound, context, inProgress)) return false;
            } else if (!typeIsAssignableFromAtLeastOneBoundOfTypeVariable(
                fromAtLeastOneBound, bound, context, inProgress)) {
              return false;
            }
          }
          return true;
        });
  }

  static boolean typeIsAssignableFromAtLeastOneBoundOfTypeVariable(
      TypeVariable fromAtLeastOneBound,
      Type isAssignable,
      GenericComparisonContext context,
      Set<List<Object>> inProgress) {
    return guarded(
        inProgress,
        List.of("fromBound", fromAtLeastOneBound, isAssignable),
        () -> {
          for (Type fromBound : fromAtLeastOneBound.getBounds()) {
            // A bound that doesn't match leaves no assumptions
            int mark = context.getAssumedTypes().size();
            if (fromBound instanceof TypeVariable) {
              if (typeIsAssignableFromAtLeastOneBoundOfTypeVariable(
                  (TypeVariable) fromBound, isAssignable, context, inProgress)) return true;
            } else if (TypeComparator.isTypeAssignable1(fromBound, isAssignable, context)) {
              return true;
            }
            context.dropAssumedTypesSince(mark);
          }
          return false;
        });
  }

  @Override
  public boolean isAssignableFromVariableToMaterialized(
      TypeVariable fromCallFunctionParameterType, Type toGlobalFunctionParameterType) {
    // We check if non-variable global function type is assignable from one of it's bounds.
    // Since GlobalFunction type is non-variable, there is no type assumption/reversing and this
    // comparison is regular.
    return typeIsAssignableFromAtLeastOneBoundOfTypeVariable(
        fromCallFunctionParameterType, toGlobalFunctionParameterType, this, boundChecksInProgress);

    // Since global function type is not variable, there is no related type assumption.
  }

  static boolean typeIsAssignableToAllBoundsOfTypeVariable(
      Type fromCallType,
      TypeVariable allGlobalBoundsAreAssignable,
      GenericComparisonContext context,
      Set<List<Object>> inProgress) {
    return guarded(
        inProgress,
        List.of("toAllBounds", fromCallType, allGlobalBoundsAreAssignable),
        () -> {
          for (Type boundMustBeAssignable : allGlobalBoundsAreAssignable.getBounds()) {
            if (boundMustBeAssignable instanceof TypeVariable) {
              if (!typeIsAssignableToAllBoundsOfTypeVariable(
                  fromCallType, (TypeVariable) boundMustBeAssignable, context, inProgress)) return false;
            } else if (!TypeComparator.isTypeAssignable1(fromCallType, boundMustBeAssignable, context)) {
              return false;
            }
          }
          return true;
        });
  }

  @Override
  public boolean isAssignableMaterializedToVariable(
      Type fromCallFunctionParameterType, TypeVariable toGlobalFunctionParameterType) {
    // Global function variable type should be able to assume the type imposed by call function
    // type.
    // Therefore, all global function type bounds must be assignable FROM call function type.
    // Call function type >= Global function type
    // In the context of the call, global function's TypeVariable assumes the given CallFunction type, in the top
    // level Flow's scope (as for a TypeVariable, see isAssignableVariable): provisionally while its bounds are
    // checked, then recorded
    Type callFunctionTopLevelType =
        fromFlowRecord.toFlowScope(fromCallFunctionParameterType, fromCallFunction, fromCallFunctionFlowType);
    boolean result =
        provisionalAssignments.check(
            toGlobalFunctionParameterType,
            callFunctionTopLevelType,
            () ->
                typeIsAssignableToAllBoundsOfTypeVariable(
                    fromCallFunctionParameterType, toGlobalFunctionParameterType, this, boundChecksInProgress));
    if (result) {
      assumedTypes.add(
          new GlobalFunctionAssumedType(toGlobalFunctionParameterType.getName(), callFunctionTopLevelType));
    }
    return result;
  }

  private final List<GlobalFunctionAssumedType> assumedTypes = new ArrayList<>();

  @Override
  public List<GlobalFunctionAssumedType> getAssumedTypes() {
    return Collections.unmodifiableList(assumedTypes);
  }

  @Override
  public void dropAssumedTypesSince(int mark) {
    assumedTypes.subList(mark, assumedTypes.size()).clear();
  }
}
