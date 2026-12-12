package com.flower.engine.runner.parameters.comparison;

import com.flower.engine.runner.parameters.comparison.context.GenericComparisonContext;
import com.google.common.base.Preconditions;
import java.io.Serializable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;

// TODO: implement polymorphic type comparator - to enable less strict comparison
public class TypeComparator {
  /**
   * Determine whether [type1, type2] is any combination of {option1, option2}
   *
   * @param type1 Type1
   * @param type2 Type2
   * @param option1 Option1
   * @param option2 Option2
   * @return true, IIF [type1, type2] is a combination of {option1, option2}
   */
  private static boolean compareWithOptions(Type type1, Type type2, Type option1, Type option2) {
    return ((type1.equals(option1) || type1.equals(option2))
        && (type2.equals(option1) || type2.equals(option2)));
  }

  /**
   * Determine if "type" is assignable from "from"
   *
   * @param to type
   * @param from type from parameter "type" should be assignable from this type
   * @return true, IFF "type" is assignable from "from"
   */
  public static boolean isTypeAssignable1(Type from, Type to, GenericComparisonContext context) {
    // 0. "to" is a wildcard (e.g. "?" in "Class<?>"), as a type argument: compared by its bounds, also for a type
    // variable "from", whose own bounds don't tell which type it is (e.g. T, bounded by Object, to "? super String")
    if (to instanceof WildcardType) {
      return isAssignableToWildcard(from, (WildcardType) to, context);
    }

    // 1. At least One of {"from, "to"} is a Generic Type (e.g. "T" in "class Cls<T> {}")
    if (from instanceof TypeVariable && to instanceof TypeVariable) {
      // Both from and to are generic.
      return Preconditions.checkNotNull(context)
          .isAssignableVariable((TypeVariable) from, (TypeVariable) to);
    } else if (from instanceof TypeVariable) {
      // from is generic, to is not generic.
      return Preconditions.checkNotNull(context)
          .isAssignableFromVariableToMaterialized((TypeVariable) from, to);
    } else if (to instanceof TypeVariable) {
      // from is not generic, to is generic.
      // This can happen when a generic variable is materialized
      return Preconditions.checkNotNull(context)
          .isAssignableMaterializedToVariable(from, (TypeVariable) to);
    }

    // 1.1 "from" is a wildcard, as a type argument
    if (from instanceof WildcardType) {
      // "? super X" may be any supertype of X, so only Object is assignable from it
      if (to.equals(Object.class)) return true;
      WildcardType wildcard = (WildcardType) from;
      if (wildcard.getLowerBounds().length > 0) return false;
      return isAnyAssignable(wildcard.getUpperBounds(), to, context);
    }

    // 2. At least One of {"from, "to"} is a Parameterized Type (e.g. List<String>)
    if (from instanceof ParameterizedType && to instanceof ParameterizedType) {
      // both "from" and "to" are Parameterized
      return ParameterizedTypeComparator.isParameterizedTypeAssignable(
          (ParameterizedType) from, (ParameterizedType) to, context);
    } else if (!(from instanceof ParameterizedType) && to instanceof ParameterizedType) {
      // "from" isn't Parameterized, "to" is Parameterized
      // RawType -> ParameterizedType can't be cast in Flower
      // e.g. raw "List" can't be assigned to "List<String>"
      if (!(from instanceof Class) || ParameterizedTypeComparator.isRawGenericClass((Class<?>) from)) return false;
      // A non-generic class, e.g. "class Prices implements Pollable<BigDecimal>" to "Pollable<BigDecimal>": compare
      // its matching supertype, unless that's only reachable through a raw type
      Type supertype =
          ParameterizedTypeComparator.findSupertype(from, (Class<?>) ((ParameterizedType) to).getRawType());
      return supertype instanceof ParameterizedType
          && ParameterizedTypeComparator.isParameterizedTypeAssignable(
              (ParameterizedType) supertype, (ParameterizedType) to, context);
    } else if (from instanceof ParameterizedType) {
      // "from" is Parameterized, "to" isn't Parameterized
      // in this case we ignore Type parameters on "from" and compare raw type with "to"
      // i.e. we allow "List<String>" to be assigned to raw "List"
      from = ((ParameterizedType) from).getRawType();
    }

    // 3. Neither of {"from", "to"} is Parameterized or Generic
    // 3.1 Basic types
    if (to.equals(Object.class)) return true;

    if (compareWithOptions(to, from, void.class, Void.class)
        || compareWithOptions(to, from, byte.class, Byte.class)
        || compareWithOptions(to, from, short.class, Short.class)
        || compareWithOptions(to, from, int.class, Integer.class)
        || compareWithOptions(to, from, long.class, Long.class)
        || compareWithOptions(to, from, float.class, Float.class)
        || compareWithOptions(to, from, double.class, Double.class)
        || compareWithOptions(to, from, boolean.class, Boolean.class)
        || compareWithOptions(to, from, char.class, Character.class)) return true;

    // 2. Raw classes
    if (to instanceof Class && from instanceof Class) {
      return ((Class) to).isAssignableFrom((Class) from);
    }

    // 3. Arrays
    if (to instanceof GenericArrayType && from instanceof GenericArrayType) {
      return isTypeAssignable1(
          ((GenericArrayType) from).getGenericComponentType(),
          ((GenericArrayType) to).getGenericComponentType(),
          context);
    }

    // Generic array (e.g. List<String>[]) to an array class (e.g. Object[]), or to an array's supertype; generic
    // arrays' components aren't primitive, so never to a primitive array (e.g. T[] to int[])
    if (to instanceof Class && from instanceof GenericArrayType) {
      Class<?> toClass = (Class<?>) to;
      if (!toClass.isArray()) return toClass == Cloneable.class || toClass == Serializable.class;
      Class<?> toComponent = toClass.getComponentType();
      return !toComponent.isPrimitive()
          && isTypeAssignable1(((GenericArrayType) from).getGenericComponentType(), toComponent, context);
    }

    // Array class (e.g. String[]) to a generic array (e.g. Comparable<String>[]); generic arrays' components aren't
    // primitive
    if (to instanceof GenericArrayType && from instanceof Class && ((Class<?>) from).isArray()) {
      Class<?> fromComponent = ((Class<?>) from).getComponentType();
      return !fromComponent.isPrimitive()
          && isTypeAssignable1(fromComponent, ((GenericArrayType) to).getGenericComponentType(), context);
    }

    return false;
  }

  /**
   * Whether "from" (a type, or a wildcard) fits wildcard "to": it's assignable to all of "to"'s upper bounds, and all
   * of "to"'s lower bounds are assignable to it, e.g. Object to "? super Order", or "? extends Sub" to "? extends
   * Base". Assumptions made by a failed comparison are dropped.
   */
  private static boolean isAssignableToWildcard(Type from, WildcardType to, GenericComparisonContext context) {
    int mark = context.getAssumedTypes().size();
    if (fitsWildcard(from, to, context)) return true;
    context.dropAssumedTypesSince(mark);
    return false;
  }

  private static boolean fitsWildcard(Type from, WildcardType to, GenericComparisonContext context) {
    Type[] fromUpperBounds;
    Type[] fromLowerBounds;
    if (from instanceof WildcardType) {
      fromUpperBounds = ((WildcardType) from).getUpperBounds();
      fromLowerBounds = ((WildcardType) from).getLowerBounds();
    } else {
      fromUpperBounds = new Type[] {from};
      fromLowerBounds = new Type[] {from};
    }
    for (Type upperBound : to.getUpperBounds()) {
      if (!upperBound.equals(Object.class) && !isAnyAssignable(fromUpperBounds, upperBound, context)) return false;
    }
    for (Type lowerBound : to.getLowerBounds()) {
      boolean fits = false;
      for (Type fromLowerBound : fromLowerBounds) {
        // A lower bound is compared the other way round, "to"'s to "from"'s, but comparison contexts are directional:
        // they resolve "from"'s type variables on one side and "to"'s on the other. So lower bounds with type
        // variables aren't supported, and don't fit (e.g. T to "? super String", or "? super T" to anything)
        if (containsTypeVariable(lowerBound) || containsTypeVariable(fromLowerBound)) continue;
        if (isTypeAssignable1(lowerBound, fromLowerBound, context)) {
          fits = true;
          break;
        }
      }
      if (!fits) return false;
    }
    return true;
  }

  /** Whether any of {@code from} is assignable to {@code to}; assumptions made by failed attempts are dropped. */
  private static boolean isAnyAssignable(Type[] from, Type to, GenericComparisonContext context) {
    for (Type type : from) {
      int mark = context.getAssumedTypes().size();
      if (isTypeAssignable1(type, to, context)) return true;
      context.dropAssumedTypesSince(mark);
    }
    return false;
  }

  /** Whether {@code type} mentions a type variable, e.g. T, List<T>, T[] or "? extends T". */
  public static boolean containsTypeVariable(Type type) {
    if (type instanceof TypeVariable) return true;
    if (type instanceof ParameterizedType) {
      ParameterizedType parameterized = (ParameterizedType) type;
      Type owner = parameterized.getOwnerType();
      if (owner != null && containsTypeVariable(owner)) return true;
      for (Type argument : parameterized.getActualTypeArguments()) {
        if (containsTypeVariable(argument)) return true;
      }
      return false;
    }
    if (type instanceof GenericArrayType) {
      return containsTypeVariable(((GenericArrayType) type).getGenericComponentType());
    }
    if (type instanceof WildcardType) {
      WildcardType wildcard = (WildcardType) type;
      for (Type bound : wildcard.getUpperBounds()) {
        if (containsTypeVariable(bound)) return true;
      }
      for (Type bound : wildcard.getLowerBounds()) {
        if (containsTypeVariable(bound)) return true;
      }
    }
    return false;
  }
}
