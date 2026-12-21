package com.flower.conf;

import java.util.Set;
import java.util.function.Supplier;

/**
 * Engine that runs Flows: registration of FlowTypes, initialization, and access to registered FlowTypes.
 *
 * <p>Implemented by {@code com.flower.engine.Flower}. Extensions (e.g. persistence) install themselves on an
 * engine with its own API, without wrapping it: they register DI profiles, EventProfiles, and their own startup
 * checks with {@link #registerConfigurationValidator}, which run inside {@link #initialize}, before the engine can
 * run Flows.
 *
 * <p>Lifecycle: register everything (Flows, EventProfiles, Global Functions, DI profiles, configuration
 * validators), then call {@link #initialize} once. Structural registration is frozen as soon as {@code
 * initialize()} is called: later {@code register...} calls throw {@link IllegalStateException}, also while it's in
 * progress (e.g. from a validator) or after it has failed. {@code initialize()} is one-shot: a failed engine can't
 * be initialized again; create a new one. Runtime policies ({@code set...}) can be changed at any time.
 * Registration and {@code initialize()} may be called from different threads: each registration call either
 * completes before {@code initialize()} starts, or is rejected (before validating its arguments, except null
 * checks). The guarantee is per call, not per group of calls: an extension registering several things (e.g. a DI
 * profile, an EventProfile and a validator) must do so before the engine is shared with whatever initializes it.
 * {@link #newEventProfileState} may be called at any time, from any thread.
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
   * Sets what {@link FlowResumer#resume} does with given EventProfile states whose EventProfile isn't attached
   * to the Flow: fail the resume, or drop them with a warning. Defaults to {@link
   * UnattachedEventProfileStates#FAIL}. Can be changed at any time.
   *
   * @param policy policy
   */
  void setUnattachedEventProfileStates(UnattachedEventProfileStates policy);

  /**
   * What {@link FlowResumer#resume} does with given EventProfile states whose EventProfile isn't attached to
   * the Flow, see {@link #setUnattachedEventProfileStates}. E.g. for a persistence layer, which has to apply
   * it itself to saved states it can't, or shouldn't, deserialize.
   *
   * @return policy
   */
  UnattachedEventProfileStates getUnattachedEventProfileStates();

  /**
   * Sets what happens to a preset {@code @State(init = Init.INJECTED)} field, one already non-null when a Flow
   * or EventProfile instance is created: fail the Flow, keep the value, or overwrite it with the injected one.
   * Defaults to {@link PresetInjectedFields#FAIL}. Can be changed at any time; applies to Flows created
   * afterwards, new or resumed. Read once per creation, for both the Flow and its EventProfiles. No policy
   * bypasses registration-time provider validation. Resumes after AFTER_FLOW or FLOW_EXCEPTION don't inject.
   *
   * @param policy policy
   */
  void setPresetInjectedFields(PresetInjectedFields policy);

  /**
   * What happens to preset {@code @State(init = Init.INJECTED)} fields, see {@link #setPresetInjectedFields}.
   *
   * @return policy
   */
  PresetInjectedFields getPresetInjectedFields();

  /**
   * Registers a Dependency Injection profile: a single instance, shared by all Flows, whose {@code
   * @DependencyInjectionState} getters fill the {@code @State(init = Init.INJECTED)} fields of the Flows and
   * EventProfiles it's attached to ({@code @Inject}, or as a default).
   *
   * <p>Register DI profiles before the Flows and EventProfiles that use them: their INJECTED fields are resolved
   * when they're registered, so wiring errors are reported right away. Registering a default profile later
   * re-checks the Flows and EventProfiles already registered, and fails if it would break one of them (e.g. two
   * profiles providing the same field). See docs/dependency-injection.md.
   *
   * @param type the DI profile type, annotated with {@code @DependencyInjectionProfile}, the key {@code @Inject}
   *     refers to; may be an interface; can't be generic; one instance per type
   * @param instance thread-safe instance of {@code type}, used by all Flows concurrently; its getters return
   *     dependencies managed outside the Flows, never per-Flow resources that need cleanup (a Flow failing while it's
   *     created fires no Events, and fields injected before a failing getter stay set)
   * @param isDefault true - attached to every Flow and EventProfile, unless disabled with {@code
   *     @DisableDefaultDependencyInjection}
   * @param <P> DI profile type
   * @throws IllegalStateException if the type or its getters are invalid, it's already registered, it breaks a
   *     Flow or EventProfile already registered, or {@link #initialize} has been called: DI registration is
   *     frozen when initialization starts
   */
  <P> void registerDependencyInjectionProfile(Class<P> type, P instance, boolean isDefault);

  /**
   * {@link #registerDependencyInjectionProfile(Class, Object, boolean)}, not as a default DI profile.
   *
   * @param type DI profile type
   * @param instance thread-safe instance of {@code type}
   * @param <P> DI profile type
   */
  default <P> void registerDependencyInjectionProfile(Class<P> type, P instance) {
    registerDependencyInjectionProfile(type, instance, false);
  }

  /**
   * {@link #registerDependencyInjectionProfile(Class, Object, boolean)}, with the type being the single type
   * annotated with {@code @DependencyInjectionProfile} in {@code instance}'s class hierarchy (its class,
   * superclasses and interfaces).
   *
   * @param instance thread-safe DI profile instance
   * @param isDefault true - attached to every Flow and EventProfile, unless disabled
   * @throws IllegalStateException if there are no such types, or several: use the explicit-type form
   */
  void registerDependencyInjectionProfile(Object instance, boolean isDefault);

  /**
   * {@link #registerDependencyInjectionProfile(Object, boolean)}, not as a default DI profile.
   *
   * @param instance thread-safe DI profile instance
   */
  default void registerDependencyInjectionProfile(Object instance) {
    registerDependencyInjectionProfile(instance, false);
  }

  /**
   * Registers FlowTypes. Their dependencies (EventProfiles, Global Functions, the FlowTypes of child Flows, ...)
   * must be registered separately, see {@link #registerFlowWithDependencies}.
   *
   * @param flowTypes FlowTypes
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
   * <p>Not discovered: default EventProfiles (see {@link #registerEventProfile(Class, boolean)}), DI profiles
   * (see {@link #registerDependencyInjectionProfile(Class, Object, boolean)}), and child Flows only known at
   * runtime (a dynamic {@code @FlowFactory} with a type variable).
   *
   * @param flowTypes FlowTypes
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
   * @param isDefault true - attached to every Flow, unless disabled with {@code @DisableDefaultEventProfiles}
   */
  void registerEventProfile(Class<?> eventProfileContainer, boolean isDefault);

  /**
   * Registers an EventProfile whose state, one per Flow, is created by {@code stateFactory} instead of the
   * EventProfile's no-arg constructor. Event Functions are static, so per-engine dependencies reach them
   * through the profile's state: either via Dependency Injection ({@code @Inject} + {@code @State(init =
   * Init.INJECTED)}, see {@link #registerDependencyInjectionProfile}), or via a {@code @State final} field set
   * by this factory (e.g. when an extension wires private runtime objects without exposing a DI profile).
   *
   * <p>Register it before {@link #registerFlowWithDependencies} discovers it, which would register it without
   * the factory. States given on resume ({@link FlowResume}) are used as they are, without the factory.
   *
   * <p>The factory is called whenever a Flow is created (also on resume, for EventProfiles whose state isn't
   * given), and by {@link #newEventProfileState}, on the calling or a scheduler thread. So it must be
   * thread-safe, cheap and non-blocking: only wrap dependencies that already exist, no I/O, and no closeable
   * per-Flow resources (if creating a Flow fails, e.g. in another profile's factory, no cleanup Event runs).
   * Dependencies shared by all states (e.g. a store) must be thread-safe, aren't Flow data (never
   * {@code @Persist} them), and are owned by whoever created them (the engine's user, or an extension),
   * not by the states.
   *
   * @param eventProfileContainer EventProfile type; can't be generic
   * @param isDefault true - attached to every Flow, unless disabled with {@code @DisableDefaultEventProfiles}
   * @param stateFactory creates a new state for each Flow; must return an instance of exactly {@code
   *     eventProfileContainer} (not a subclass), never null; thread-safe
   * @param <P> EventProfile type
   */
  <P> void registerEventProfile(Class<P> eventProfileContainer, boolean isDefault, Supplier<P> stateFactory);

  /**
   * {@link #registerEventProfile(Class, boolean, Supplier)}, not as a default EventProfile.
   *
   * @param eventProfileContainer EventProfile type; can't be generic
   * @param stateFactory creates a new state for each Flow, see {@link #registerEventProfile(Class, boolean,
   *     Supplier)}
   * @param <P> EventProfile type
   */
  default <P> void registerEventProfile(Class<P> eventProfileContainer, Supplier<P> stateFactory) {
    registerEventProfile(eventProfileContainer, false, stateFactory);
  }

  /**
   * Creates a new state of a registered EventProfile, the same way the engine does for a new Flow: with its
   * state factory if it was registered with one, otherwise with its no-arg constructor (which may be private).
   * E.g. for a persistence layer that restores saved fields into it, then passes it to {@link FlowResume}.
   *
   * <p>This only constructs the state; it doesn't inject its {@code @State(init = Init.INJECTED)} fields.
   * Injection and initialized-field verification happen when the Flow execution instance is created.
   *
   * @param eventProfileContainer registered EventProfile type
   * @param <P> EventProfile type
   * @return new EventProfile state
   * @throws IllegalStateException if the type isn't registered, or the state can't be created
   */
  <P> P newEventProfileState(Class<P> eventProfileContainer);

  /**
   * Registers a validator of the engine's effective configuration, run by {@link #initialize} after the engine's
   * own validation, and before the engine can run Flows. Validators run in registration order; the first one
   * that throws fails {@code initialize()}.
   *
   * @param validator validator
   * @throws IllegalStateException if {@link #initialize} has been called, even if it's still in progress or failed
   */
  void registerConfigurationValidator(FlowerConfigurationValidator validator);

  /**
   * Validates and initializes everything registered, then runs the {@link #registerConfigurationValidator
   * configuration validators}. Flows can run only after it succeeds: until then, and forever if it fails, {@link
   * #getFlowExec}, {@link #getFlowResumer}, {@link #getFlowTypes} and {@link #getEventProfiles} throw.
   *
   * @throws IllegalStateException if called more than once (including from a configuration validator, while it's
   *     in progress), or if the configuration is invalid
   */
  void initialize();

  /**
   * @param flowType registered FlowType
   * @param <T> FlowType
   * @return the FlowType's executor, to run Flows
   * @throws IllegalStateException if not initialized, or the type isn't registered
   */
  <T> FlowExec<T> getFlowExec(Class<T> flowType);

  /**
   * Starts Flows of {@code flowType} at a given point of their execution, e.g. to debug a Flow from a
   * hand-made state, or to resume a saved Flow. See {@link FlowResume}.
   *
   * @param flowType registered FlowType
   * @param <T> FlowType
   * @return the FlowType's resumer
   * @throws IllegalStateException if not initialized, or the type isn't registered
   */
  <T> FlowResumer<T> getFlowResumer(Class<T> flowType);

  /**
   * All registered FlowTypes, including those registered as dependencies (e.g. by {@link
   * #registerFlowWithDependencies}: the FlowTypes of child Flows and of {@code @FlowRepo} lookups, and
   * FlowSuperTypes).
   *
   * @return FlowTypes, unmodifiable
   * @throws IllegalStateException if not initialized
   */
  Set<Class<?>> getFlowTypes();

  /**
   * The EventProfiles attached to Flows of {@code flowType}: default EventProfiles, minus those disabled with
   * {@code @DisableDefaultEventProfiles}, plus those from {@code @EventProfiles}. Empty for an abstract FlowType
   * type, which never runs.
   *
   * @param flowType registered FlowType
   * @return EventProfile types, unmodifiable
   * @throws IllegalStateException if not initialized, or the type isn't registered
   */
  Set<Class<?>> getEventProfiles(Class<?> flowType);

  /** Shuts down the engine's scheduler: running Flows are interrupted. */
  void shutdownScheduler();
}
