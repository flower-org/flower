package com.flower.conf;

import java.util.Set;

/**
 * Read-only view of an engine's effective configuration, as resolved by {@link FlowerEngine#initialize}: given
 * to {@link FlowerConfigurationValidator}s, before the engine can run Flows.
 */
public interface FlowerConfiguration {
  /**
   * All registered FlowTypes, including those registered as dependencies (e.g. by {@link
   * FlowerEngine#registerFlowWithDependencies}: the FlowTypes of child Flows and of {@code @FlowRepo} lookups,
   * and FlowSuperTypes).
   *
   * @return FlowTypes, unmodifiable
   */
  Set<Class<?>> getFlowTypes();

  /**
   * The EventProfiles attached to Flows of {@code flowType}: default EventProfiles, minus those disabled with
   * {@code @DisableDefaultEventProfiles}, plus those from {@code @EventProfiles}. Empty for an abstract FlowType
   * type, which never runs.
   *
   * @param flowType registered FlowType
   * @return EventProfile types, unmodifiable
   * @throws IllegalStateException if the type isn't registered
   */
  Set<Class<?>> getEventProfiles(Class<?> flowType);
}
