package com.flower.engine.function;

import com.flower.anno.flow.Init;
import com.flower.utilities.FlowerException;

import java.lang.reflect.Field;

public class StateField {
  public final Class<?> stateFieldClass;
  public final Field field;
  /** {@code @State} name, which may differ from the Java field's. */
  public final String stateFieldName;
  public final boolean isFinal;
  public final boolean isNullable;
  /** {@code @State(init)}. */
  public final Init init;

  public StateField(
      Class<?> stateFieldClass,
      Field field,
      String stateFieldName,
      boolean isFinal,
      boolean isNullable,
      Init init) {
    this.stateFieldClass = stateFieldClass;
    this.field = field;
    this.stateFieldName = stateFieldName;
    this.field.setAccessible(true);
    this.isFinal = isFinal;
    this.isNullable = isNullable;
    this.init = init;
  }

  /** See {@code StateFieldRecord.isInitializedOnCreation()}. */
  public boolean isInitializedOnCreation() {
    return !isNullable && (isFinal || field.getType().isPrimitive() || init != Init.NONE);
  }

  /** Whether the field is filled by Dependency Injection: read-only for functions. */
  public boolean isInjected() {
    return init == Init.INJECTED;
  }

  /** Whether the field's @State(init = INITIALIZED / INJECTED) declaration must be verified on creation. */
  public boolean mustBeVerifiedOnCreation() {
    return init != Init.NONE && !field.getType().isPrimitive();
  }

  public Object getFieldValue(Object flowState) {
    try {
      return field.get(flowState);
    } catch (IllegalAccessException e) {
      throw new FlowerException(e);
    }
  }

  public void updateFieldValue(Object flowState, Object newValue) {
    try {
      field.set(flowState, newValue);
    } catch (IllegalAccessException e) {
      throw new FlowerException(e);
    }
  }
}
