package com.flower.engine.configuration;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.engine.runner.parameters.comparison.ParameterizedTypeComparator;
import com.flower.engine.runner.parameters.comparison.TypeComparator;
import com.flower.engine.runner.parameters.comparison.context.MaterializedTypesContext;
import com.google.common.base.Preconditions;
import com.google.common.primitives.Primitives;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/** A registered Dependency Injection profile: its type, the shared instance, and its providers by name. */
public class DependencyInjectionProfileRecord {
  /** A {@link DependencyInjectionState} getter of a DI profile. */
  public static final class Provider {
    /** The provided dependency's name. */
    public final String name;
    public final Method getter;
    /**
     * The getter's return type, resolved against the profile type; boxed if primitive, since reflection returns boxed
     * values: an {@code int getValue()} provides an Integer, injectable into a Number or Serializable field.
     */
    public final Type type;

    Provider(String name, Method getter, Type type) {
      this.name = name;
      this.getter = getter;
      this.type = type;
    }
  }

  /** The type Flows and EventProfiles attach with {@code @Inject}; may be an interface. */
  public final Class<?> type;
  public final Object instance;
  public final boolean isDefault;
  /** By dependency name. */
  public final Map<String, Provider> providers;

  /**
   * @throws IllegalStateException if {@code type} isn't a non-generic {@link DependencyInjectionProfile}, {@code
   *     instance} isn't one of it, or a getter is invalid
   */
  public DependencyInjectionProfileRecord(Class<?> type, Object instance, boolean isDefault) {
    if (!type.isAnnotationPresent(DependencyInjectionProfile.class)) {
      throw new IllegalStateException(
          String.format("DI profile type [%s] must be annotated with @DependencyInjectionProfile", type.getName()));
    }
    if (type.getTypeParameters().length > 0) {
      throw new IllegalStateException(String.format("DI profile type [%s] can't be generic", type.getName()));
    }
    if (!type.isInstance(instance)) {
      throw new IllegalStateException(
          String.format(
              "DI profile instance of [%s] isn't a [%s]", instance.getClass().getName(), type.getName()));
    }
    this.type = type;
    this.instance = instance;
    this.isDefault = isDefault;
    this.providers = Collections.unmodifiableMap(loadProviders(type, instance.getClass()));
  }

  /**
   * {@link DependencyInjectionState} getters of {@code type}, following Java's override rules (JLS 8.4.8) rather
   * than the order supertypes are declared or visited in. A getter is a non-static, non-private method with no
   * parameters; its declarations in {@code type} and its supertypes form one method (a family, see {@link
   * #families}), and only those: an unrelated package-private method of the same name in another package isn't
   * part of it.
   *
   * <ul>
   *   <li>a family is a provider if any of its declarations is annotated; overrides needn't repeat the annotation;
   *   <li>the provided name comes from the annotated declarations not overridden by another annotated one, which
   *       must agree (e.g. sibling interfaces naming the same method differently are an error);
   *   <li>its type is the most specific return type among the declarations not overridden at all (e.g. a covariant
   *       override, annotated or not);
   *   <li>no declaration of it, including those of {@code instanceClass} that implement it, may be {@code
   *       @Nullable}.
   * </ul>
   *
   * Annotations only on {@code instanceClass}'s own methods are ignored: the profile type defines the providers.
   */
  static Map<String, Provider> loadProviders(Class<?> type, Class<?> instanceClass) {
    Map<String, List<Method>> declarationsByName = getterDeclarations(type, type);
    Map<String, List<Method>> instanceDeclarationsByName = getterDeclarations(instanceClass, null);

    Map<String, Provider> providers = new LinkedHashMap<>();
    for (List<Method> declarations : declarationsByName.values()) {
      for (List<Method> family : families(declarations, type)) {
        List<Method> annotated = new ArrayList<>();
        for (Method declaration : family) {
          if (declaration.isAnnotationPresent(DependencyInjectionState.class)) annotated.add(declaration);
        }
        if (annotated.isEmpty()) continue;

        String name = providedName(type, notOverridden(annotated, family, type));
        Method getter = mostSpecific(type, notOverridden(family, family, type));
        checkNotNullable(
            type,
            getter,
            Preconditions.checkNotNull(instanceDeclarationsByName.get(getter.getName())),
            instanceClass);

        Provider other = providers.get(name);
        if (other != null) {
          throw new IllegalStateException(
              String.format(
                  "DI profile [%s] provides [%s] twice: [%s] and [%s]",
                  type.getName(), name, describe(other.getter), describe(getter)));
        }
        getter.setAccessible(true);
        providers.put(name, new Provider(name, getter, boxed(resolveType(type, getter))));
      }
    }
    return providers;
  }

  /**
   * Getter declarations in {@code type}'s hierarchy, by method name; synthetic and bridge methods excluded.
   *
   * @param validatedFor if not null, the profile type its annotated methods are validated for
   */
  static Map<String, List<Method>> getterDeclarations(Class<?> type, @Nullable Class<?> validatedFor) {
    Map<String, List<Method>> declarations = new LinkedHashMap<>();
    for (Class<?> c : hierarchy(type)) {
      for (Method method : c.getDeclaredMethods()) {
        if (method.isSynthetic() || method.isBridge()) continue;
        if (validatedFor != null && method.isAnnotationPresent(DependencyInjectionState.class)) {
          validateGetter(validatedFor, method);
        }
        if (isGetter(method)) {
          declarations.computeIfAbsent(method.getName(), k -> new ArrayList<>()).add(method);
        }
      }
    }
    return declarations;
  }

  /** The wrapper class of a primitive type, e.g. Integer for int; other types as they are. */
  static Type boxed(Type type) {
    return type instanceof Class && ((Class<?>) type).isPrimitive() ? Primitives.wrap((Class<?>) type) : type;
  }

  /** {@code type}, its superclasses and all its interfaces, except Object. */
  static Set<Class<?>> hierarchy(Class<?> type) {
    Set<Class<?>> hierarchy = new LinkedHashSet<>();
    Deque<Class<?>> toVisit = new ArrayDeque<>();
    toVisit.add(type);
    while (!toVisit.isEmpty()) {
      Class<?> c = toVisit.poll();
      if (c == Object.class || !hierarchy.add(c)) continue;
      if (c.getSuperclass() != null) toVisit.add(c.getSuperclass());
      toVisit.addAll(Arrays.asList(c.getInterfaces()));
    }
    return hierarchy;
  }

  /** A method that can be a getter and take part in overriding: non-static, non-private, no parameters. */
  static boolean isGetter(Method method) {
    int modifiers = method.getModifiers();
    return !Modifier.isStatic(modifiers) && !Modifier.isPrivate(modifiers) && method.getParameterCount() == 0;
  }

  static boolean isPackagePrivate(Method method) {
    int modifiers = method.getModifiers();
    return !Modifier.isPublic(modifiers) && !Modifier.isProtected(modifiers) && !Modifier.isPrivate(modifiers);
  }

  /** Same runtime package: same package name and class loader. */
  static boolean samePackage(Class<?> a, Class<?> b) {
    return a.getPackageName().equals(b.getPackageName()) && a.getClassLoader() == b.getClassLoader();
  }

  /**
   * Whether {@code sub} overrides {@code sup} directly (JLS 8.4.8.1), from {@code context}, the class or interface
   * both are members of: it's declared in a proper subtype, and {@code sup} is public or protected, or package-private
   * in the same package; or {@code context} is a class, {@code sub} a public method of one of its superclasses, and
   * {@code sup} a method of one of its interfaces.
   */
  static boolean overridesDirectly(Method sub, Method sup, Class<?> context) {
    Class<?> subType = sub.getDeclaringClass();
    Class<?> supType = sup.getDeclaringClass();
    if (subType == supType) return false;
    if (supType.isAssignableFrom(subType)) return !isPackagePrivate(sup) || samePackage(subType, supType);
    // JLS 8.4.8.1: a public method a class declares or inherits overrides, from that class, a method of its interfaces,
    // even if the class declaring it doesn't implement them, e.g. Implementation.value() overrides Contract.value()
    // from "class Profile extends Implementation implements Contract"
    return !context.isInterface()
        && !subType.isInterface()
        && supType.isInterface()
        && Modifier.isPublic(sub.getModifiers())
        && subType.isAssignableFrom(context)
        && supType.isAssignableFrom(context);
  }

  /** Whether {@code sub} overrides {@code sup}, directly or through other {@code declarations}. */
  static boolean overrides(Method sub, Method sup, List<Method> declarations, Class<?> context) {
    Set<Method> reached = new LinkedHashSet<>();
    Deque<Method> toVisit = new ArrayDeque<>();
    toVisit.add(sub);
    while (!toVisit.isEmpty()) {
      Method current = toVisit.poll();
      for (Method candidate : declarations) {
        if (overridesDirectly(current, candidate, context) && reached.add(candidate)) {
          if (candidate.equals(sup)) return true;
          toVisit.add(candidate);
        }
      }
    }
    return false;
  }

  /**
   * Same-name getter declarations grouped into the methods they are in the profile: joined when one overrides the
   * other, and public or protected ones are joined, since a type inherits them as one method. A package-private
   * declaration overridden by none of them (e.g. an unrelated one in another package) is a method of its own.
   */
  static List<List<Method>> families(List<Method> declarations, Class<?> context) {
    int size = declarations.size();
    int[] parent = new int[size];
    for (int i = 0; i < size; i++) parent[i] = i;
    int firstInherited = -1;
    for (int i = 0; i < size; i++) {
      Method declaration = declarations.get(i);
      if (!isPackagePrivate(declaration)) {
        if (firstInherited < 0) firstInherited = i;
        else union(parent, firstInherited, i);
      }
      for (int j = 0; j < size; j++) {
        if (overridesDirectly(declaration, declarations.get(j), context)) union(parent, i, j);
      }
    }
    Map<Integer, List<Method>> families = new LinkedHashMap<>();
    for (int i = 0; i < size; i++) {
      families.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(declarations.get(i));
    }
    return new ArrayList<>(families.values());
  }

  static int find(int[] parent, int i) {
    while (parent[i] != i) i = parent[i] = parent[parent[i]];
    return i;
  }

  static void union(int[] parent, int a, int b) {
    parent[find(parent, a)] = find(parent, b);
  }

  /**
   * The {@code candidates} not overridden by another candidate. Whether one overrides another is decided through the
   * whole {@code family}: e.g. a package-private annotated getter is overridden by an annotated one in another
   * package through an unannotated public override in its own package.
   */
  static List<Method> notOverridden(List<Method> candidates, List<Method> family, Class<?> context) {
    List<Method> result = new ArrayList<>();
    for (Method declaration : candidates) {
      boolean overridden = false;
      for (Method other : candidates) {
        if (overrides(other, declaration, family, context)) {
          overridden = true;
          break;
        }
      }
      if (!overridden) result.add(declaration);
    }
    return result;
  }

  static String providedName(Class<?> type, List<Method> annotated) {
    Set<String> names = new LinkedHashSet<>();
    for (Method method : annotated) {
      names.add(dependencyName(method, Preconditions.checkNotNull(method.getAnnotation(DependencyInjectionState.class))));
    }
    if (names.size() > 1) {
      throw new IllegalStateException(
          String.format(
              "Getter [%s()] of DI profile [%s] is annotated with conflicting @DependencyInjectionState names %s: %s",
              annotated.get(0).getName(), type.getName(), names, describeAll(annotated)));
    }
    return names.iterator().next();
  }

  /** The declaration whose return type (resolved against {@code type}) is assignable to all the others'. */
  static Method mostSpecific(Class<?> type, List<Method> declarations) {
    for (Method candidate : declarations) {
      if (candidate.getTypeParameters().length > 0) validateGetter(type, candidate);
      Type candidateType = resolveType(type, candidate);
      boolean mostSpecific = true;
      for (Method other : declarations) {
        Type otherType = resolveType(type, other);
        if (!candidateType.equals(otherType)
            && !TypeComparator.isTypeAssignable1(candidateType, otherType, MaterializedTypesContext.INSTANCE)) {
          mostSpecific = false;
          break;
        }
      }
      if (mostSpecific) return candidate;
    }
    throw new IllegalStateException(
        String.format(
            "Getter [%s()] of DI profile [%s] has no most specific return type among %s",
            declarations.get(0).getName(), type.getName(), describeAll(declarations)));
  }

  /**
   * No declaration of {@code getter}'s method may be @Nullable: those in the profile type's hierarchy, and the
   * instance's implementations, i.e. the family of {@code getter} among {@code instanceDeclarations}.
   */
  static void checkNotNullable(
      Class<?> type, Method getter, List<Method> instanceDeclarations, Class<?> instanceClass) {
    for (List<Method> family : families(instanceDeclarations, instanceClass)) {
      if (!family.contains(getter)) continue;
      for (Method declaration : family) {
        if (declaration.isAnnotationPresent(Nullable.class)) {
          throw new IllegalStateException(
              String.format(
                  "Getter [%s] of DI profile [%s] can't be @Nullable, including in overrides and implementations: "
                      + "model an optional dependency with a no-op implementation or Optional<T>",
                  describe(declaration), type.getName()));
        }
      }
    }
  }

  static void validateGetter(Class<?> type, Method method) {
    String problem = null;
    if (Modifier.isStatic(method.getModifiers())) problem = "can't be static";
    else if (Modifier.isPrivate(method.getModifiers())) problem = "can't be private: private methods aren't overridable";
    else if (method.getParameterCount() > 0) problem = "can't have parameters";
    else if (method.getReturnType() == void.class) problem = "must return a value";
    else if (method.getTypeParameters().length > 0) problem = "can't be generic";
    else if (method.isAnnotationPresent(Nullable.class))
      problem = "can't be @Nullable: model an optional dependency with a no-op implementation or Optional<T>";
    if (problem != null) {
      throw new IllegalStateException(
          String.format(
              "@DependencyInjectionState getter [%s] of DI profile [%s] %s", describe(method), type.getName(), problem));
    }
  }

  /** The getter's return type, with type variables of the profile's supertypes resolved against the profile type. */
  static Type resolveType(Class<?> type, Method method) {
    Type returnType = method.getGenericReturnType();
    Type declaring = ParameterizedTypeComparator.findSupertype(type, method.getDeclaringClass());
    if (declaring instanceof ParameterizedType) {
      returnType = ParameterizedTypeComparator.substituteArguments(declaring, returnType);
    }
    if (TypeComparator.containsTypeVariable(returnType)) {
      throw new IllegalStateException(
          String.format(
              "@DependencyInjectionState getter [%s] of DI profile [%s] returns [%s], whose type variables the "
                  + "profile type doesn't resolve",
              describe(method), type.getName(), returnType.getTypeName()));
    }
    return returnType;
  }

  /** {@code getKucoinClient()} and {@code kucoinClient()} give {@code kucoinClient}, {@code isEnabled()} {@code enabled}. */
  static String dependencyName(Method method, DependencyInjectionState annotation) {
    String name = annotation.name().trim();
    if (!name.isEmpty()) return name;
    String methodName = method.getName();
    for (String prefix : new String[] {"get", "is"}) {
      if (methodName.length() > prefix.length()
          && methodName.startsWith(prefix)
          && Character.isUpperCase(methodName.charAt(prefix.length()))) {
        return decapitalize(methodName.substring(prefix.length()));
      }
    }
    return methodName;
  }

  /** As JavaBeans: {@code KucoinClient} gives {@code kucoinClient}, but {@code URL} stays {@code URL}. */
  static String decapitalize(String name) {
    if (name.length() > 1 && Character.isUpperCase(name.charAt(1))) return name;
    return Character.toLowerCase(name.charAt(0)) + name.substring(1);
  }

  static String describe(Method method) {
    return method.getDeclaringClass().getName() + "." + method.getName() + "()";
  }

  static List<String> describeAll(List<Method> methods) {
    List<String> descriptions = new ArrayList<>();
    for (Method method : methods) descriptions.add(describe(method));
    return descriptions;
  }
}
