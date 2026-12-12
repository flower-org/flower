package com.flower.engine.runner.state;

import com.flower.conf.PresetInjectedFields;
import com.flower.engine.configuration.InjectionBinding;
import com.flower.engine.function.StateField;
import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableList;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;

/** Fills the {@code @State(init = Init.INJECTED)} fields of a new Flow or EventProfile instance from DI getters. */
public class Injector {
  static final class Injection {
    final StateField field;
    final String stateFieldName;
    final Object profileInstance;
    final Class<?> profileType;
    final Method getter;

    Injection(StateField field, InjectionBinding binding) {
      this.field = field;
      this.stateFieldName = binding.stateFieldName;
      this.profileInstance = binding.profile.instance;
      this.profileType = binding.profile.type;
      this.getter = binding.provider.getter;
    }
  }

  public static final Injector NONE = new Injector(ImmutableList.of());

  final ImmutableList<Injection> injections;

  Injector(ImmutableList<Injection> injections) {
    this.injections = injections;
  }

  /**
   * @param bindings INJECTED fields bound to DI getters, by {@code @State} name
   * @param stateAccess the state fields of the same Flow or EventProfile type
   */
  public static Injector of(Map<String, InjectionBinding> bindings, StateAccessConfig stateAccess) {
    ImmutableList.Builder<Injection> injections = ImmutableList.builder();
    for (InjectionBinding binding : bindings.values()) {
      StateField field = Preconditions.checkNotNull(stateAccess.getFieldRecord(binding.stateFieldName));
      Preconditions.checkState(field.isInjected(), "State field [%s] isn't INJECTED", binding.stateFieldName);
      injections.add(new Injection(field, binding));
    }
    return new Injector(injections.build());
  }

  /**
   * Calls each bound getter once and sets its field; preset (non-null) fields are handled by {@code policy}.
   *
   * @param description e.g. "Flow [MyFlow]", for error messages
   * @throws IllegalStateException if a field is preset with {@link PresetInjectedFields#FAIL}, or a getter
   *     throws (the cause) or returns null
   */
  public void inject(Object state, PresetInjectedFields policy, String description) {
    for (Injection injection : injections) {
      if (injection.field.getFieldValue(state) != null) {
        if (policy == PresetInjectedFields.PREFER_PRESET) continue;
        if (policy == PresetInjectedFields.FAIL) {
          throw new IllegalStateException(
              String.format(
                  "State field [%s] of %s is @State(init = INJECTED), but it's already set: leave it to Dependency "
                      + "Injection (e.g. don't set it in a constructor), or set PresetInjectedFields to "
                      + "PREFER_PRESET or PREFER_INJECTED.",
                  injection.stateFieldName, description));
        }
      }
      Object value;
      try {
        value = injection.getter.invoke(injection.profileInstance);
      } catch (InvocationTargetException e) {
        throw new IllegalStateException(
            String.format(
                "DI getter [%s.%s()] of DI profile [%s] failed, injecting state field [%s] of %s",
                injection.getter.getDeclaringClass().getName(),
                injection.getter.getName(),
                injection.profileType.getName(),
                injection.stateFieldName,
                description),
            e.getCause());
      } catch (IllegalAccessException e) {
        throw new IllegalStateException(
            String.format(
                "Can't call DI getter [%s.%s()], injecting state field [%s] of %s",
                injection.getter.getDeclaringClass().getName(),
                injection.getter.getName(),
                injection.stateFieldName,
                description),
            e);
      }
      if (value == null) {
        throw new IllegalStateException(
            String.format(
                "DI getter [%s.%s()] of DI profile [%s] returned null, injecting state field [%s] of %s",
                injection.getter.getDeclaringClass().getName(),
                injection.getter.getName(),
                injection.profileType.getName(),
                injection.stateFieldName,
                description));
      }
      injection.field.updateFieldValue(state, value);
    }
  }
}
