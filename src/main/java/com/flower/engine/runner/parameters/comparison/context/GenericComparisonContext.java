package com.flower.engine.runner.parameters.comparison.context;

import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.List;

public interface GenericComparisonContext {
  /** "from" IS a TypeVariable, "to" IS a TypeVariable */
  boolean isAssignableVariable(TypeVariable from, TypeVariable to);

  /** "from" IS a TypeVariable, "to" is NOT a TypeVariable */
  boolean isAssignableFromVariableToMaterialized(TypeVariable from, Type to);

  /** "from" is NOT a TypeVariable, "to" IS a TypeVariable */
  boolean isAssignableMaterializedToVariable(Type from, TypeVariable to);

  /**
   * Every type a Global Function's type variable assumed in the comparisons made with this context, in order,
   * e.g. both T = String and T = Integer for {@code Outer<Integer>.Inner<String>} into {@code
   * Outer<T>.Inner<T>}. All assumptions for a type variable must agree (see StepCallContextCreator).
   */
  List<GlobalFunctionAssumedType> getAssumedTypes();

  /**
   * Drops the assumptions made since {@code getAssumedTypes().size()} was {@code mark}: by a failed attempt
   * among alternatives, e.g. a bound that didn't match.
   */
  default void dropAssumedTypesSince(int mark) {}

  /** The assumptions of {@code contexts}, in order. */
  static List<GlobalFunctionAssumedType> assumedTypes(GenericComparisonContext... contexts) {
    List<GlobalFunctionAssumedType> assumedTypes = new ArrayList<>();
    for (GenericComparisonContext context : contexts) {
      assumedTypes.addAll(context.getAssumedTypes());
    }
    return assumedTypes;
  }
}
