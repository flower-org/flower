package com.flower.engine.runner.parameters.comparison.context;

import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.List;

/**
 * Context for comparing types without type variables, e.g. a DI getter's type and an injected field's type, both
 * resolved against concrete classes: no type variable is assignable to or from anything.
 */
public final class MaterializedTypesContext implements GenericComparisonContext {
  public static final MaterializedTypesContext INSTANCE = new MaterializedTypesContext();

  private MaterializedTypesContext() {}

  @Override
  public boolean isAssignableVariable(TypeVariable from, TypeVariable to) {
    return false;
  }

  @Override
  public boolean isAssignableFromVariableToMaterialized(TypeVariable from, Type to) {
    return false;
  }

  @Override
  public boolean isAssignableMaterializedToVariable(Type from, TypeVariable to) {
    return false;
  }

  @Override
  public List<GlobalFunctionAssumedType> getAssumedTypes() {
    return List.of();
  }
}
