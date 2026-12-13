package com.flower.conf;

import java.util.Set;

/**
 * Read-only view of an engine's effective configuration, as resolved by {@link FlowerEngine#initialize}: given
 * to {@link FlowerConfigurationValidator}s, before the engine can run Flows.
 */
public interface FlowerConfiguration {
  /**
   * All registered Flow types, including those registered as dependencies (e.g. by {@link
   * FlowerEngine#registerFlowWithDependencies}: child Flows, {@code @FlowRepo} Flows, {@code @FlowType(extendz)}
   * parents).
   *
   * @return Flow types, unmodifiable
   */
  Set<Class<?>> getFlowTypes();

  /**
   * The EventProfiles attached to Flows of {@code flowType}: default EventProfiles, minus those disabled with
   * {@code @DisableDefaultEventProfiles}, plus those from {@code @EventProfiles}. Empty for an abstract Flow
   * type, which never runs.
   *
   * @param flowType registered Flow type
   * @return EventProfile types, unmodifiable
   * @throws IllegalStateException if the type isn't registered
   */
  Set<Class<?>> getEventProfiles(Class<?> flowType);
}
