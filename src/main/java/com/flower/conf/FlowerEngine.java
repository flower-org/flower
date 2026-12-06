package com.flower.conf;

import java.util.Set;

/**
 * Engine that runs Flows: registration, initialization, and access to registered Flow types.
 *
 * <p>Implemented by {@code com.flower.engine.Flower}. Extensions (e.g. persistence) can wrap an engine, adding
 * their own checks or behavior, and delegating the rest.
 */
public interface FlowerEngine {
  /**
   * Sets the handler for exceptions raised by NON_BLOCKING, BLOCKING and SYNCHRONIZED Event Functions, which
   * otherwise don't affect the Flow. Defaults to {@link EventExceptionHandler#LOGGING}. Can be changed at any
   * time.
   *
   * @param handler handler
   */
  void setEventExceptionHandler(EventExceptionHandler handler);

  /**
   * Registers Flow types. Their dependencies (EventProfiles, Global Functions, child Flows, ...) must be
   * registered separately, see {@link #registerFlowWithDependencies}.
   *
   * @param flowTypes Flow types
   */
  void registerFlow(Class<?>... flowTypes);

  /**
   * Registers {@code flowTypes} and, recursively, everything they need to initialize: the Flows,
   * EventProfiles and Global Function containers referenced from their annotations ({@code
   * @EventProfiles}, {@code @StepCall}, {@code @TransitCall}, {@code @EventCall}, {@code
   * @FlowType(extendz)}, ...) and their function parameter types ({@code FlowFactoryPrm<ChildFlow>},
   * {@code FlowRepoPrm<OtherFlow>}, ...). Types already registered are skipped, so it can be combined
   * with the other {@code register} methods.
   *
   * <p>Not discovered: default EventProfiles (see {@link #registerEventProfile(Class, boolean)}), and
   * child Flows only known at runtime (a dynamic {@code @FlowFactory} with a type variable).
   *
   * @param flowTypes Flow types
   */
  void registerFlowWithDependencies(Class<?>... flowTypes);

  /**
   * Registers a Global Function container. Containers can't be generic, Global Functions can.
   *
   * @param globalFunctionContainer container type
   */
  void registerGlobalFunctions(Class<?> globalFunctionContainer);

  /**
   * Registers an EventProfile, attached to the Flows that list it in {@code @EventProfiles}.
   *
   * @param eventProfileContainer EventProfile type; can't be generic
   */
  void registerEventProfile(Class<?> eventProfileContainer);

  /**
   * Registers an EventProfile.
   *
   * @param eventProfileContainer EventProfile type; can't be generic
   * @param isDefault true - attached to every Flow, unless disabled with {@code @DisableEventProfiles}
   */
  void registerEventProfile(Class<?> eventProfileContainer, boolean isDefault);

  /** Validates and initializes everything registered. Flows can run only after it. */
  void initialize();

  /**
   * @param flowType registered Flow type
   * @param <T> Flow type
   * @return the Flow type's executor, to run Flows
   * @throws IllegalStateException if not initialized, or the type isn't registered
   */
  <T> FlowExec<T> getFlowExec(Class<T> flowType);

  /**
   * Starts Flows of {@code flowType} at a given point of their execution, e.g. to debug a Flow from a
   * hand-made state, or to resume a saved Flow. See {@link FlowResume}.
   *
   * @param flowType registered Flow type
   * @param <T> Flow type
   * @return the Flow type's resumer
   * @throws IllegalStateException if not initialized, or the type isn't registered
   */
  <T> FlowResumer<T> getFlowResumer(Class<T> flowType);

  /**
   * All registered Flow types, including those registered as dependencies (e.g. by {@link
   * #registerFlowWithDependencies}: child Flows, {@code @FlowRepo} Flows, {@code @FlowType(extendz)} parents).
   *
   * @return Flow types, unmodifiable
   * @throws IllegalStateException if not initialized
   */
  Set<Class<?>> getFlowTypes();

  /**
   * The EventProfiles attached to Flows of {@code flowType}: from {@code @EventProfiles}, plus default
   * EventProfiles, minus those disabled with {@code @DisableEventProfiles}.
   *
   * @param flowType registered Flow type
   * @return EventProfile types, unmodifiable
   * @throws IllegalStateException if not initialized, or the type isn't registered
   */
  Set<Class<?>> getEventProfiles(Class<?> flowType);

  /** Shuts down the engine's scheduler: running Flows are interrupted. */
  void shutdownScheduler();
}
