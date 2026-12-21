package com.flower.engine.configuration;

/**
 * An {@code @State(init = Init.INJECTED)} field of a FlowType or EventProfile, bound to the DI getter that fills it.
 */
public class InjectionBinding {
  /** {@code @State} name. */
  public final String stateFieldName;
  public final DependencyInjectionProfileRecord profile;
  public final DependencyInjectionProfileRecord.Provider provider;

  InjectionBinding(
      String stateFieldName,
      DependencyInjectionProfileRecord profile,
      DependencyInjectionProfileRecord.Provider provider) {
    this.stateFieldName = stateFieldName;
    this.profile = profile;
    this.provider = provider;
  }
}
