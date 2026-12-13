package com.flower.conf;

/**
 * Extra startup validation of an engine's configuration, e.g. by a library adding its own annotations or
 * requirements (persistence, auditing, mandatory monitoring profiles, ...), without the engine knowing about
 * them. Registered with {@link FlowerEngine#registerConfigurationValidator}.
 *
 * <p>Runs in {@link FlowerEngine#initialize}, after the engine has resolved and validated its own configuration,
 * and before the engine can run Flows: if a validator throws, {@code initialize()} fails with that exception, and
 * the engine stays unavailable for execution.
 */
@FunctionalInterface
public interface FlowerConfigurationValidator {
  /**
   * Validates the engine's effective configuration.
   *
   * @param configuration the engine's resolved configuration
   * @throws RuntimeException to reject the configuration, failing {@link FlowerEngine#initialize}
   */
  void validate(FlowerConfiguration configuration);
}
