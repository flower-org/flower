package com.flower.conf;

import com.flower.engine.runner.FlowFactoryPrmImpl;
import com.flower.engine.runner.FlowRunner;
import com.google.common.base.Preconditions;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import javax.annotation.Nullable;

import java.util.concurrent.CompletableFuture;

public class FactoryOfFlowTypeFactories<T> implements FlowRepoPrm<T> {
  @Nullable final String parentFlowName;
  final String functionName;
  final String functionParameterName;
  @Nullable final Class<?> declaringFlowType;

  final FlowRunner flowRunner;
  @Nullable InternalFlowExec<T> flowExec;
  @Nullable Class<?> targetFlowType;

  final boolean dynamic;
  final ParameterizedType genericParameterType;

  public FactoryOfFlowTypeFactories(
      @Nullable String parentFlowName,
      String functionName,
      String functionParameterName,
      FlowRunner flowRunner,
      boolean dynamic,
      ParameterizedType genericParameterType) {
    this(
        parentFlowName,
        functionName,
        functionParameterName,
        null,
        flowRunner,
        dynamic,
        genericParameterType);
  }

  public FactoryOfFlowTypeFactories(
      @Nullable String parentFlowName,
      String functionName,
      String functionParameterName,
      @Nullable Class<?> declaringFlowType,
      FlowRunner flowRunner,
      boolean dynamic,
      ParameterizedType genericParameterType) {
    this.parentFlowName = parentFlowName;
    this.functionName = functionName;
    this.functionParameterName = functionParameterName;
    this.declaringFlowType = declaringFlowType;
    this.dynamic = dynamic;
    this.flowRunner = flowRunner;
    this.flowExec = null;
    this.targetFlowType = null;
    this.genericParameterType = genericParameterType;
  }

  public FlowFactoryPrm<T> getFactory(FlowId flowId) {
    return new FlowFactoryPrmImpl<>(Preconditions.checkNotNull(flowExec), flowId, this);
  }

  public boolean isDynamic() {
    return dynamic;
  }

  public String getFunctionParameterName() {
    return functionParameterName;
  }

  @Nullable
  public Class<?> getTargetFlowType() {
    return targetFlowType;
  }

  public Type getTargetFlowGenericType() {
    return genericParameterType.getActualTypeArguments()[0];
  }

  @Nullable
  public Class<?> getDeclaringFlowType() {
    return declaringFlowType;
  }

  @SuppressWarnings("unchecked")
  public void initFlowExec() {
    if (dynamic) {
      flowExec = flowRunner.getDynamicFlowExec();
    } else {
      Type genericParameterFlowType = genericParameterType.getActualTypeArguments()[0];
      Class<?> resolvedFlowType =
          resolveFlowClass(
              genericParameterFlowType, parentFlowName, functionName, functionParameterName);
      targetFlowType = resolvedFlowType;
      flowExec = (InternalFlowExec<T>) flowRunner.getInternalFlowExec(resolvedFlowType);
    }
  }

  private static Class<?> resolveFlowClass(
      Type type,
      @Nullable String parentFlowName,
      String functionName,
      String functionParameterName) {
    if (type instanceof Class<?>) {
      return (Class<?>) type;
    }
    if (type instanceof ParameterizedType) {
      Type rawType = ((ParameterizedType) type).getRawType();
      if (rawType instanceof Class<?>) {
        return (Class<?>) rawType;
      }
    }
    throw new IllegalStateException(
        String.format(
            "Non-dynamic @FlowFactory parameter must specify a concrete FlowType, got [%s]. FlowType: [%s] Function/Call: [%s] Parameter: [%s]",
            type.getTypeName(), parentFlowName, functionName, functionParameterName));
  }

  @Override
  @Nullable
  public CompletableFuture<T> getFlowFuture(FlowId flowId) {
    //TODO: implement type safety
    return (CompletableFuture<T>)flowRunner.getFlowFuture(flowId);
  }
}
