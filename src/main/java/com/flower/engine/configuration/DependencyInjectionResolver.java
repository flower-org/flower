package com.flower.engine.configuration;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DisableDefaultDependencyInjection;
import com.flower.anno.di.Inject;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.engine.runner.parameters.comparison.ParameterizedTypeComparator;
import com.google.common.base.Preconditions;
import com.flower.engine.runner.parameters.comparison.TypeComparator;
import com.flower.engine.runner.parameters.comparison.context.MaterializedTypesContext;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * Binds the {@code @State(init = Init.INJECTED)} fields of a FlowType or EventProfile to the getters of its DI
 * profiles: the engine's defaults, minus {@link DisableDefaultDependencyInjection}, plus {@link Inject}. See
 * docs/dependency-injection.md, "Which DI profiles apply" and "Resolution".
 */
final class DependencyInjectionResolver {
  private DependencyInjectionResolver() {}

  /**
   * @param type a Flow or EventProfile type
   * @param description e.g. "Flow [MyFlow]", for error messages
   * @param profiles registered DI profiles, by type
   * @param defaultProfiles default DI profiles, in registration order
   * @return bindings by {@code @State} name; empty for an abstract FlowType, which never runs
   * @throws IllegalStateException if the DI annotations are invalid, or a field can't be bound
   */
  static Map<String, InjectionBinding> resolve(
      Class<?> type,
      boolean isFlow,
      String description,
      Map<Class<?>, DependencyInjectionProfileRecord> profiles,
      List<Class<?>> defaultProfiles) {
    Inject inject = type.getAnnotation(Inject.class);
    DisableDefaultDependencyInjection disable = type.getAnnotation(DisableDefaultDependencyInjection.class);

    if (isFlow && Modifier.isAbstract(type.getModifiers())) {
      if (inject != null || disable != null) {
        throw new IllegalStateException(
            String.format(
                "Abstract FlowType can't have @Inject or @DisableDefaultDependencyInjection: it never runs, and "
                    + "FlowSubTypes don't inherit them; declare them on the concrete FlowTypes. %s",
                description));
      }
      // Its INJECTED fields are bound for each concrete FlowSubType, which resolves their type variables; their
      // declarations are checked now, to fail fast
      injectedStateFields(type, true, description);
      return Map.of();
    }

    List<Class<?>> injected = inject == null ? List.of() : Arrays.asList(inject.value());
    Set<Class<?>> disabled = disable == null ? Set.of() : new HashSet<>(Arrays.asList(disable.value()));
    boolean disableAll = disable != null && disable.all();
    if (disable != null && disableAll == !disabled.isEmpty()) {
      throw new IllegalStateException(
          String.format(
              "@DisableDefaultDependencyInjection must set either value or all = true, not both or neither. %s",
              description));
    }
    checkProfileTypes("@Inject", injected, description);
    checkProfileTypes("@DisableDefaultDependencyInjection", disabled, description);
    Set<Class<?>> listedAndDisabled = new LinkedHashSet<>(injected);
    listedAndDisabled.retainAll(disabled);
    if (!listedAndDisabled.isEmpty()) {
      throw new IllegalStateException(
          String.format(
              "DI profiles both in @Inject and @DisableDefaultDependencyInjection. %s DI profiles: %s",
              description, names(listedAndDisabled)));
    }

    Set<Class<?>> attachedTypes = new LinkedHashSet<>();
    if (!disableAll) {
      for (Class<?> defaultProfile : defaultProfiles) {
        if (!disabled.contains(defaultProfile)) attachedTypes.add(defaultProfile);
      }
    }
    attachedTypes.addAll(injected);
    List<DependencyInjectionProfileRecord> attached = new ArrayList<>();
    for (Class<?> attachedType : attachedTypes) {
      DependencyInjectionProfileRecord profile = profiles.get(attachedType);
      if (profile == null) {
        throw new IllegalStateException(
            String.format(
                "@Inject refers to DI profile [%s], which isn't registered: register DI profiles before the Flows "
                    + "and EventProfiles that use them. %s",
                attachedType.getName(), description));
      }
      attached.add(profile);
    }

    Map<String, InjectionBinding> bindings = new LinkedHashMap<>();
    for (Map.Entry<String, InjectedField> entry : injectedFields(type, isFlow, description).entrySet()) {
      bindings.put(entry.getKey(), bind(entry.getKey(), entry.getValue(), attached, isFlow, description));
    }
    return Collections.unmodifiableMap(bindings);
  }

  /** An INJECTED field, with its type resolved against the concrete type. */
  static final class InjectedField {
    final Field field;
    final Type type;

    InjectedField(Field field, Type type) {
      this.field = field;
      this.type = type;
    }
  }

  static InjectionBinding bind(
      String name,
      InjectedField field,
      List<DependencyInjectionProfileRecord> attached,
      boolean isFlow,
      String description) {
    List<DependencyInjectionProfileRecord> providing =
        attached.stream().filter(p -> p.providers.containsKey(name)).collect(Collectors.toList());
    if (providing.isEmpty()) {
      throw new IllegalStateException(
          String.format(
              "INJECTED state field [%s] of %s has no provider: none of its DI profiles %s has a "
                  + "@DependencyInjectionState getter for [%s]. %s",
              name,
              description,
              names(attached.stream().map(p -> p.type).collect(Collectors.toList())),
              name,
              isFlow
                  ? "FlowSubTypes must repeat their FlowSuperType's @Inject."
                  : "EventProfiles don't get the DI profiles of their Flows: declare @Inject on the EventProfile."));
    }
    if (providing.size() > 1) {
      throw new IllegalStateException(
          String.format(
              "INJECTED state field [%s] of %s is provided by several DI profiles: %s. Attach a wrapper profile "
                  + "instead of the colliding ones.",
              name, description, names(providing.stream().map(p -> p.type).collect(Collectors.toList()))));
    }
    DependencyInjectionProfileRecord profile = providing.get(0);
    DependencyInjectionProfileRecord.Provider provider = Preconditions.checkNotNull(profile.providers.get(name));
    if (!provider.type.equals(field.type)
        && !TypeComparator.isTypeAssignable1(provider.type, field.type, MaterializedTypesContext.INSTANCE)) {
      throw new IllegalStateException(
          String.format(
              "INJECTED state field [%s] of %s has type [%s], not assignable from [%s] returned by [%s] of DI "
                  + "profile [%s]",
              name,
              description,
              field.type.getTypeName(),
              provider.type.getTypeName(),
              DependencyInjectionProfileRecord.describe(provider.getter),
              profile.type.getName()));
    }
    return new InjectionBinding(name, profile, provider);
  }

  /**
   * INJECTED fields by {@code @State} name: an EventProfile's own, or a FlowType's and those inherited through
   * {@code @FlowType(extendz)}, where a FlowSubType's {@code @State} name shadows its FlowSuperType's.
   */
  static Map<String, InjectedField> injectedFields(Class<?> type, boolean isFlow, String description) {
    Map<String, InjectedField> injected = new LinkedHashMap<>();
    for (Map.Entry<String, Field> entry : injectedStateFields(type, isFlow, description).entrySet()) {
      Field field = entry.getValue();
      injected.put(
          entry.getKey(), new InjectedField(field, resolveFieldType(type, field, entry.getKey(), isFlow, description)));
    }
    return injected;
  }

  /** The INJECTED {@code @State} fields of {@link #injectedFields}, with their declarations validated. */
  static Map<String, Field> injectedStateFields(Class<?> type, boolean isFlow, String description) {
    Map<String, Field> stateFields = new LinkedHashMap<>();
    for (Class<?> c : isFlow ? flowChain(type) : List.<Class<?>>of(type)) {
      // A FlowSubType's @State name shadows its FlowSuperType's, but two in one class are an error. initialize()
      // reports it; with an INJECTED one, it's reported now, since it decides which field is injected
      Map<String, Field> declared = new HashMap<>();
      for (Field field : c.getDeclaredFields()) {
        State state = field.getAnnotation(State.class);
        if (state != null) {
          String name = state.name().trim().isEmpty() ? field.getName() : state.name();
          Field other = declared.putIfAbsent(name, field);
          if (other != null && (state.init() == Init.INJECTED || isInjected(other))) {
            throw new IllegalStateException(
                String.format(
                    "Duplicate state field name for a Flow. Field: [%s] Java fields: [%s], [%s] class [%s]. %s",
                    name, other.getName(), field.getName(), c.getName(), description));
          }
          stateFields.putIfAbsent(name, field);
        }
      }
    }
    Map<String, Field> injected = new LinkedHashMap<>();
    for (Map.Entry<String, Field> entry : stateFields.entrySet()) {
      Field field = entry.getValue();
      State state = Preconditions.checkNotNull(field.getAnnotation(State.class));
      if (state.init() != Init.INJECTED) continue;
      validateInitDeclaration(field, state, entry.getKey(), description);
      injected.put(entry.getKey(), field);
    }
    return injected;
  }

  static boolean isInjected(Field field) {
    State state = field.getAnnotation(State.class);
    return state != null && state.init() == Init.INJECTED;
  }

  /**
   * Validates {@code @State(init)} against the field's declaration.
   *
   * @throws IllegalStateException for INITIALIZED / INJECTED and @Nullable, or a static, final or primitive
   *     INJECTED field
   */
  static void validateInitDeclaration(Field field, State state, String name, String description) {
    String problem = null;
    if (state.init() != Init.NONE && field.isAnnotationPresent(Nullable.class)) {
      problem = String.format("can't be both @Nullable and @State(init = %s)", state.init());
    } else if (state.init() == Init.INJECTED) {
      if (Modifier.isStatic(field.getModifiers())) problem = "is INJECTED, so it can't be static";
      else if (Modifier.isFinal(field.getModifiers()))
        problem = "is INJECTED, so it can't be final: the engine sets it";
      else if (field.getType().isPrimitive()) problem = "is INJECTED, so it can't be primitive: use the boxed type";
    }
    if (problem != null) {
      throw new IllegalStateException(String.format("State field [%s] of %s %s", name, description, problem));
    }
  }

  /** The field's type with the type variables of its declaring class resolved against {@code type}. */
  static Type resolveFieldType(Class<?> type, Field field, String name, boolean isFlow, String description) {
    Type fieldType = field.getGenericType();
    Class<?> declaringClass = field.getDeclaringClass();
    // Start from the generic superclass, e.g. Base<String> of Child<X> extends Base<String>: findSupertype treats a
    // generic Class itself (Child) as raw, which would erase Base's type arguments
    Type superclass = type.getGenericSuperclass();
    Type declaring =
        declaringClass == type || superclass == null
            ? null
            : ParameterizedTypeComparator.findSupertype(superclass, declaringClass);
    if (declaring instanceof ParameterizedType) {
      fieldType = ParameterizedTypeComparator.substituteArguments(declaring, fieldType);
    }
    if (TypeComparator.containsTypeVariable(fieldType)) {
      throw new IllegalStateException(
          String.format(
              "INJECTED state field [%s] of %s has type [%s], whose type variables the concrete %s doesn't "
                  + "resolve",
              name, description, fieldType.getTypeName(), isFlow ? "Flow" : "EventProfile"));
    }
    return fieldType;
  }

  /** The FlowType and its FlowSuperTypes (@FlowType(extendz)), closest first. */
  static List<Class<?>> flowChain(Class<?> flowType) {
    List<Class<?>> chain = new ArrayList<>();
    Set<Class<?>> seen = new HashSet<>();
    for (Class<?> c = flowType; c != null && c != void.class && seen.add(c); ) {
      chain.add(c);
      FlowType annotation = c.getAnnotation(FlowType.class);
      c = annotation == null ? null : annotation.extendz();
    }
    return chain;
  }

  static void checkProfileTypes(String annotation, Iterable<Class<?>> types, String description) {
    for (Class<?> type : types) {
      if (!type.isAnnotationPresent(DependencyInjectionProfile.class)) {
        throw new IllegalStateException(
            String.format(
                "%s lists a class that isn't a @DependencyInjectionProfile. %s Class: [%s]",
                annotation, description, type.getName()));
      }
    }
  }

  static List<String> names(Iterable<Class<?>> types) {
    List<String> names = new ArrayList<>();
    for (Class<?> type : types) names.add(type.getName());
    return names;
  }
}
