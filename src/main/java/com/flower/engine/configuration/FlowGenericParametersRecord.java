package com.flower.engine.configuration;

import com.flower.engine.runner.parameters.comparison.ParameterizedTypeComparator;
import com.google.common.reflect.TypeToken;
import java.lang.reflect.GenericDeclaration;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * Generic type parameters of a Flow type, through its {@code @FlowType(extendz)} parents: what a type variable
 * declared by a parent Flow becomes in this Flow, e.g. for {@code class Child<X> extends Parent<List<X>>}, the
 * parent's {@code T} is {@code List<X>} in Child.
 *
 * <p>A parent Flow is always the Flow's Java superclass (see {@link FlowTypeRecord#mergeWithParent}), so the
 * substitution is the Java type system's: done hop by hop with {@link
 * ParameterizedTypeComparator#substituteArguments}, and a raw parent erases (JLS 4.8).
 */
public class FlowGenericParametersRecord {
  public final Class<?> flowType;

  private @Nullable FlowGenericParametersRecord parentGenericParametersRecord;

  public FlowGenericParametersRecord(Class<?> flowType) {
    this.flowType = flowType;
  }

  @Nullable
  public FlowGenericParametersRecord getParentGenericParametersRecord() {
    return parentGenericParametersRecord;
  }

  public void mergeWithParentGenericParametersRecord(
      @Nullable FlowGenericParametersRecord parentGenericParametersRecord) {
    this.parentGenericParametersRecord = parentGenericParametersRecord;
  }

  /**
   * What type variable {@code typeVariableName} of {@code fromFlowType} (this Flow, or one of its {@code
   * extendz} parents) is in this Flow: one of this Flow's own type variables, or a type built from them or
   * concrete types, e.g. {@code String} or {@code List<X>}.
   *
   * @return the corresponding type, or null if {@code fromFlowType} isn't this Flow or one of its parents, or
   *     declares no type variable of that name
   */
  @Nullable
  public Type getCorrespondingType(Class<?> fromFlowType, String typeVariableName) {
    if (!isThisOrParent(fromFlowType)) {
      return null;
    }
    Type type = null;
    for (TypeVariable<?> typeVariable : fromFlowType.getTypeParameters()) {
      if (typeVariable.getName().equals(typeVariableName)) {
        type = typeVariable;
      }
    }
    if (type == null) {
      return null;
    }
    // Down the extendz chain, from fromFlowType to this Flow, one hop at a time
    Deque<Class<?>> descendants = new ArrayDeque<>();
    for (FlowGenericParametersRecord cursor = this; !cursor.flowType.equals(fromFlowType); ) {
      descendants.push(cursor.flowType);
      cursor = Objects.requireNonNull(cursor.parentGenericParametersRecord);
    }
    while (!descendants.isEmpty()) {
      Class<?> child = descendants.pop();
      Type parent = child.getGenericSuperclass();
      if (parent instanceof ParameterizedType) {
        // e.g. the parent's T is the child's List<X> for Child<X> extends Parent<List<X>>
        type = ParameterizedTypeComparator.substituteArguments(parent, type);
      } else if (parent instanceof Class && ParameterizedTypeComparator.isRawGenericClass((Class<?>) parent)) {
        // A raw parent (Child extends Parent, Parent<T> raw, or Outer.Parent for a non-static Parent of Outer<T>)
        // erases its type variables (JLS 4.8), e.g. to the erasure of T's bound
        type = TypeToken.of(type).getRawType();
      }
      // A non-generic parent: nothing to substitute
    }
    return type;
  }

  /**
   * {@code type} in this Flow's scope: each type variable replaced by its {@link #getCorrespondingType}, e.g.
   * {@code List<X>} with a Function's X becomes {@code List<Y>} with this Flow's Y, so types from different
   * Functions and Flow fields compare equal when they're the same in this Flow. A Flow's type variable
   * corresponds through its declaring Flow; {@code function}'s, by name, through {@code functionFlowType} (the
   * Flow declaring it). Others are kept, e.g. those of an enclosing method captured by a local class.
   *
   * @param function the Function {@code type} comes from, or null (e.g. for a Flow field's type)
   */
  public Type toFlowScope(Type type, @Nullable Method function, Class<?> functionFlowType) {
    return ParameterizedTypeComparator.substitute(
        type,
        variable -> {
          GenericDeclaration declaration = variable.getGenericDeclaration();
          Class<?> flowType;
          if (declaration instanceof Class) {
            flowType = (Class<?>) declaration;
          } else if (declaration.equals(function)) {
            flowType = functionFlowType;
          } else {
            return variable;
          }
          Type corresponding = getCorrespondingType(flowType, variable.getName());
          return corresponding == null ? variable : corresponding;
        });
  }

  private boolean isThisOrParent(Class<?> type) {
    for (FlowGenericParametersRecord cursor = this;
        cursor != null;
        cursor = cursor.parentGenericParametersRecord) {
      if (cursor.flowType.equals(type)) {
        return true;
      }
    }
    return false;
  }
}
