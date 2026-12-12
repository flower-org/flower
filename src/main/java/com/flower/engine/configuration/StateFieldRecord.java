package com.flower.engine.configuration;

import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;

import javax.annotation.Nullable;
import java.lang.reflect.Field;

public class StateFieldRecord {
  public Class<?> stateFieldClass;
  public final Field stateField;
  final State annotation;
  public final String stateFieldName;
  public final boolean isFinal;
  public final boolean isNullable;
  /** {@code @State(init)}. */
  public final Init init;

  public StateFieldRecord(
      Class<?> stateFieldClass,
      Field stateField,
      State annotation,
      String stateFieldName,
      boolean isFinal,
      boolean isNullable) {
    this.stateFieldClass = stateFieldClass;
    this.stateField = stateField;
    this.annotation = annotation;
    this.stateFieldName = stateFieldName;
    this.isFinal = isFinal;
    this.isNullable = isNullable;
    this.init = annotation.init();
  }

  /**
   * Whether Flower's null-safety check treats the field as initialized when the Flow / EventProfile
   * instance is created: non-@Nullable, and final, primitive, or declared @State(init = INITIALIZED / INJECTED).
   */
  public boolean isInitializedOnCreation() {
    return !isNullable
        && (isFinal || stateField.getType().isPrimitive() || init != Init.NONE);
  }
}
