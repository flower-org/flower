package com.flower.engine.configuration;

import java.lang.reflect.Method;
import java.lang.reflect.Type;
import javax.annotation.Nullable;

public class FunctionReturnValueRecord {
  @Nullable public final Class<?> flowType;
  /** The Function returning the value */
  public final Method function;
  public final Type genericReturnValueType;
  public final boolean isNullable;

  public FunctionReturnValueRecord(
      @Nullable Class<?> flowType, Method function, Type genericReturnValueType, boolean isNullable) {
    this.flowType = flowType;
    this.function = function;
    this.genericReturnValueType = genericReturnValueType;
    this.isNullable = isNullable;
  }
}
