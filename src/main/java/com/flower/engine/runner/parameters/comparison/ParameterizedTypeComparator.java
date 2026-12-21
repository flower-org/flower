package com.flower.engine.runner.parameters.comparison;

import com.flower.engine.runner.parameters.comparison.context.GenericComparisonContext;
import java.lang.reflect.Array;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import javax.annotation.Nullable;
import org.apache.commons.lang3.reflect.TypeUtils;

/**
 * Assignability of parameterized types, e.g. that {@code Cls2<Integer, String>} is assignable to {@code
 * Cls1<String>} for {@code class Cls2<A, B> extends Cls1<B>}, but not to {@code Cls1<Integer>}.
 *
 * <p>The supertype of "from" matching "to"'s raw type is found by walking the hierarchy one hop at a time,
 * substituting the type arguments of each parameterized hop into its direct supertype. Type
 * arguments are then compared with {@link TypeComparator#isTypeAssignable1}: covariantly (Flower's rule, unlike
 * Java's invariance), and with a FlowType's type variables resolved by the comparison context.
 */
public class ParameterizedTypeComparator {
  /**
   * Determine whether "to" is assignable from "from"
   *
   * @param from type to assign
   * @param to type to assign to
   * @return true, IFF "to" has the same or a supertype raw type as "from", and its type arguments, and its
   *     owner's, are assignable from the corresponding (substituted) type arguments of "from", recursively
   */
  public static boolean isParameterizedTypeAssignable(
      ParameterizedType from, ParameterizedType to, GenericComparisonContext context) {
    // Raw types should be assignable
    if (!TypeComparator.isTypeAssignable1(from.getRawType(), to.getRawType(), context)) return false;

    Type matchingType = findSupertype(from, (Class<?>) to.getRawType());
    // Only reachable through a raw generic supertype: not assignable to a parameterized "to"
    if (!(matchingType instanceof ParameterizedType)) return false;

    // compare "from" and "to" type parameters, those should be assignable
    Type[] fromArguments = ((ParameterizedType) matchingType).getActualTypeArguments();
    Type[] toArguments = to.getActualTypeArguments();
    if (toArguments.length != fromArguments.length) {
      return false;
    }
    for (int i = 0; i < toArguments.length; i++) {
      if (!TypeComparator.isTypeAssignable1(fromArguments[i], toArguments[i], context)) return false;
    }
    // Owners' type arguments, e.g. Outer<String> of Outer<String>.Inner<Boolean>
    Type toOwner = to.getOwnerType();
    if (toOwner instanceof ParameterizedType) {
      Type fromOwner = ((ParameterizedType) matchingType).getOwnerType();
      return fromOwner instanceof ParameterizedType
          && isParameterizedTypeAssignable((ParameterizedType) fromOwner, (ParameterizedType) toOwner, context);
    }
    return true;
  }

  /**
   * The supertype of {@code type} whose raw type is {@code target}, with type arguments substituted through the
   * hierarchy: e.g. {@code Cls1<String>} for {@code Cls2<Integer, String>} and target {@code Cls1}.
   *
   * <p>A raw type (e.g. {@code B} in {@code class A<T> extends B}, for {@code B<X>}, or {@code Outer.Inner} for
   * a non-static {@code Inner} of {@code Outer<T>}) erases what's above it (JLS 4.8), so a target reached only
   * through one isn't found. Non-generic classes are passed through.
   *
   * @return the matching supertype, or null if not found
   */
  @Nullable
  public static Type findSupertype(Type type, Class<?> target) {
    Class<?> rawType = rawClass(type);
    if (rawType == null || !target.isAssignableFrom(rawType)) {
      return null;
    }
    if (rawType.equals(target)) {
      return type;
    }
    if (type instanceof Class && isRawGenericClass(rawType)) {
      return null;
    }
    Type genericSuperclass = rawType.getGenericSuperclass();
    if (genericSuperclass != null) {
      Type found = findSupertypeThrough(type, genericSuperclass, target);
      if (found != null) {
        return found;
      }
    }
    for (Type genericInterface : rawType.getGenericInterfaces()) {
      Type found = findSupertypeThrough(type, genericInterface, target);
      if (found != null) {
        return found;
      }
    }
    return null;
  }

  /**
   * Whether {@code clazz}, used as a type with no type arguments, is a raw type (JLS 4.8): it declares type
   * parameters, or it's a non-static member class of a raw type, e.g. {@code Outer.Inner} for {@code Outer<T>}.
   */
  public static boolean isRawGenericClass(Class<?> clazz) {
    if (clazz.getTypeParameters().length > 0) {
      return true;
    }
    Class<?> declaring = clazz.getDeclaringClass();
    return declaring != null && !Modifier.isStatic(clazz.getModifiers()) && isRawGenericClass(declaring);
  }

  @Nullable
  private static Type findSupertypeThrough(Type type, Type directSupertype, Class<?> target) {
    if (directSupertype instanceof ParameterizedType) {
      // e.g. Cls1<B> of Cls2<A, B>, with Cls2's type arguments substituted
      return findSupertype(substituteArguments(type, directSupertype), target);
    }
    // A Class: non-generic, or raw (erased, see findSupertype)
    return findSupertype(directSupertype, target);
  }

  /**
   * {@code type} with the type parameters of {@code parameterized}'s class, and of its owners, replaced by {@code
   * parameterized}'s arguments, in a single pass (see {@link #substitute}): e.g. {@code Cls1<B>} with {@code
   * Cls2<Integer, String>} for {@code class Cls2<A, B> extends Cls1<B>} gives {@code Cls1<String>}.
   */
  public static Type substituteArguments(Type parameterized, Type type) {
    Map<TypeVariable<?>, Type> mappings = hopMappings(parameterized);
    return substitute(type, variable -> mappings.getOrDefault(variable, variable));
  }

  /** The type parameters of {@code type}'s class, and of its owners, mapped to {@code type}'s arguments. */
  private static Map<TypeVariable<?>, Type> hopMappings(Type type) {
    Map<TypeVariable<?>, Type> mappings = new HashMap<>();
    for (Type current = type; current instanceof ParameterizedType; ) {
      ParameterizedType parameterized = (ParameterizedType) current;
      TypeVariable<?>[] parameters = ((Class<?>) parameterized.getRawType()).getTypeParameters();
      Type[] arguments = parameterized.getActualTypeArguments();
      for (int i = 0; i < parameters.length; i++) {
        mappings.put(parameters[i], arguments[i]);
      }
      current = parameterized.getOwnerType();
    }
    return mappings;
  }

  /**
   * Replaces the variables in {@code type} with {@code replacement}'s results, in a single pass: a substituted
   * argument is not substituted again.
   * Not Guava's TypeToken.resolveType / TypeResolver, which resolve recursively. E.g. for {@code
   * Outer<String>.Inner<T>} with {@code Outer<T>.Inner<U> extends Two<T, U>}, they'd give {@code Two<String,
   * String>} (U -> Outer.T -> String) instead of {@code Two<String, T>}, and TypeToken's introspector drops
   * mappings it sees as cycles, e.g. X -> T and T -> X for a field {@code SubBox<T>} in {@code Box<T>}, with
   * {@code SubBox<X> extends Box<X>}.
   */
  public static Type substitute(Type type, Function<TypeVariable<?>, Type> replacement) {
    if (type instanceof TypeVariable) {
      return replacement.apply((TypeVariable<?>) type);
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType parameterized = (ParameterizedType) type;
      Type owner = parameterized.getOwnerType();
      return TypeUtils.parameterizeWithOwner(
          owner == null ? null : substitute(owner, replacement),
          (Class<?>) parameterized.getRawType(),
          substitute(parameterized.getActualTypeArguments(), replacement));
    }
    if (type instanceof GenericArrayType) {
      Type component = substitute(((GenericArrayType) type).getGenericComponentType(), replacement);
      // e.g. U[] with U = String is String[].class, as in reflection; a GenericArrayType only for generic components
      return component instanceof Class
          ? Array.newInstance((Class<?>) component, 0).getClass()
          : TypeUtils.genericArrayType(component);
    }
    if (type instanceof WildcardType) {
      WildcardType wildcard = (WildcardType) type;
      return TypeUtils.wildcardType()
          .withUpperBounds(substitute(wildcard.getUpperBounds(), replacement))
          .withLowerBounds(substitute(wildcard.getLowerBounds(), replacement))
          .build();
    }
    return type;
  }

  private static Type[] substitute(Type[] types, Function<TypeVariable<?>, Type> replacement) {
    return Arrays.stream(types).map(type -> substitute(type, replacement)).toArray(Type[]::new);
  }

  @Nullable
  private static Class<?> rawClass(Type type) {
    if (type instanceof Class) {
      return (Class<?>) type;
    }
    if (type instanceof ParameterizedType) {
      return (Class<?>) ((ParameterizedType) type).getRawType();
    }
    return null;
  }
}
