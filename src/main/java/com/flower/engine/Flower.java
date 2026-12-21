package com.flower.engine;

import com.flower.conf.EventExceptionHandler;
import com.flower.conf.FlowExec;
import com.flower.conf.FlowResume;
import com.flower.conf.FlowResumer;
import com.flower.conf.FlowerConfiguration;
import com.flower.conf.FlowerConfigurationValidator;
import com.flower.conf.FlowerEngine;
import com.flower.conf.MermaidOptions;
import com.flower.conf.PresetInjectedFields;
import com.flower.conf.UnattachedEventProfileStates;
import com.flower.engine.configuration.EventProfileContainerRecord;
import com.flower.engine.configuration.FlowConfigurationRepo;
import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.engine.runner.EngineScheduler;
import com.flower.engine.runner.FlowCallContext;
import com.flower.engine.runner.FlowRunner;
import com.flower.executor.TaskCheckingExecutor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.concurrent.ScheduledExecutorService;

public class Flower implements FlowerEngine {
  // TODO: does this belong to FlowConfigurationRepo
  public void registerTransitFunctions(Class<?> transitFunctionType) {
    throw new UnsupportedOperationException();
  }

  // TODO: implement?
  // TODO: What's that about?
  private boolean implicitStateAllowed = false;

  // -------------------------------------------

  private final ScheduledExecutorService scheduler;
  private final FlowConfigurationRepo flowConfigurationRepo;
  private final FlowRunner flowRunner;
  private final List<FlowerConfigurationValidator> configurationValidators = new ArrayList<>();

  /** One-shot lifecycle: structural configuration is accepted only while CONFIGURING. */
  private enum Lifecycle {
    CONFIGURING,
    INITIALIZING,
    INITIALIZED,
    FAILED
  }

  /**
   * Guards structural registration and the CONFIGURING -> INITIALIZING transition, so a registration either
   * completes before initialize() starts, or is rejected. Not held while initializing: validators are user code.
   */
  private final Object configurationLock = new Object();

  private volatile Lifecycle lifecycle = Lifecycle.CONFIGURING;

  /**
   * Creates an engine backed by {@code scheduler}. Enable remove-on-cancel on a custom
   * {@link java.util.concurrent.ScheduledThreadPoolExecutor} so cancelled {@link
   * com.flower.eventbus.FlowEventBus#next(java.time.Duration)} timeouts are purged immediately.
   */
  public Flower(ScheduledExecutorService scheduler) {
    // Its rejections become FlowSchedulingExceptions: a Flow stopped by the engine, not by its own code
    this.scheduler = EngineScheduler.of(scheduler);
    flowConfigurationRepo = new FlowConfigurationRepo();
    flowRunner = new FlowRunner(flowConfigurationRepo, this.scheduler);
  }

  public Flower(int threadCount) {
    this(TaskCheckingExecutor.builder().corePoolSize(threadCount).build());
  }

  public Flower() {
    this(1);
  }

  /**
   * Sets the handler for exceptions raised by NON_BLOCKING, BLOCKING and SYNCHRONIZED Event
   * Functions, which otherwise don't affect the Flow. Defaults to {@link
   * EventExceptionHandler#LOGGING}. Can be changed at any time.
   */
  @Override
  public void setEventExceptionHandler(EventExceptionHandler handler) {
    flowRunner.getEventExceptionReporter().setHandler(handler);
  }

  @Override
  public void setUnattachedEventProfileStates(UnattachedEventProfileStates policy) {
    flowRunner.setUnattachedEventProfileStates(policy);
  }

  @Override
  public UnattachedEventProfileStates getUnattachedEventProfileStates() {
    return flowRunner.getUnattachedEventProfileStates();
  }

  @Override
  public void setPresetInjectedFields(PresetInjectedFields policy) {
    flowRunner.setPresetInjectedFields(policy);
  }

  @Override
  public PresetInjectedFields getPresetInjectedFields() {
    return flowRunner.getPresetInjectedFields();
  }

  @Override
  public <P> void registerDependencyInjectionProfile(Class<P> type, P instance, boolean isDefault) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(instance, "instance");
    configure(
        "DI profiles",
        () -> flowConfigurationRepo.registerDependencyInjectionProfile(type, instance, isDefault));
  }

  @Override
  public void registerDependencyInjectionProfile(Object instance, boolean isDefault) {
    Objects.requireNonNull(instance, "instance");
    // Fail fast before the reflective scan; configure() re-checks under the lock
    checkConfiguring("DI profiles", lifecycle);
    Set<Class<?>> profileTypes = new LinkedHashSet<>();
    Deque<Class<?>> toVisit = new ArrayDeque<>();
    Set<Class<?>> visited = new LinkedHashSet<>();
    toVisit.add(instance.getClass());
    while (!toVisit.isEmpty()) {
      Class<?> c = toVisit.poll();
      if (!visited.add(c)) continue;
      if (c.isAnnotationPresent(DependencyInjectionProfile.class)) profileTypes.add(c);
      if (c.getSuperclass() != null) toVisit.add(c.getSuperclass());
      toVisit.addAll(Arrays.asList(c.getInterfaces()));
    }
    if (profileTypes.size() != 1) {
      throw new IllegalStateException(
          String.format(
              "DI profile instance of [%s] must have exactly one @DependencyInjectionProfile type in its class "
                  + "hierarchy, has %s: use registerDependencyInjectionProfile(type, instance)",
              instance.getClass().getName(), profileTypes));
    }
    Class<?> type = profileTypes.iterator().next();
    configure(
        "DI profiles", () -> flowConfigurationRepo.registerDependencyInjectionProfile(type, instance, isDefault));
  }

  @Override
  public void registerFlow(final Class<?>... flowTypes) {
    configure(
        "Flows",
        () -> {
          for (Class<?> flowType : flowTypes) {
            flowConfigurationRepo.registerFlowType(flowType);
          }
        });
  }

  /**
   * Registers {@code flowTypes} and, recursively, everything they need to initialize: the Flows,
   * EventProfiles and Global Function containers referenced from their annotations ({@code
   * @EventProfiles}, {@code @StepCall}, {@code @TransitCall}, {@code @EventCall}, {@code
   * @FlowType(extendz)}, ...) and their function parameter types ({@code FlowFactoryPrm<ChildFlow>},
   * {@code FlowRepoPrm<OtherFlow>}, ...). Types already registered are skipped, so it can be combined
   * with the other {@code register} methods.
   *
   * <p>Not discovered: default EventProfiles (see {@link #registerEventProfile(Class, boolean)}), DI profiles,
   * which are instances (see {@link #registerDependencyInjectionProfile(Class, Object, boolean)}), and child Flows
   * only known at runtime (a dynamic {@code @FlowFactory} with a type variable).
   */
  @Override
  public void registerFlowWithDependencies(final Class<?>... flowTypes) {
    configure(
        "Flows",
        () -> {
          for (Class<?> flowType : flowTypes) {
            flowConfigurationRepo.registerFlowTypeWithDependencies(flowType);
          }
        });
  }

  /**
   * Builds the Mermaid diagram of {@code flowType}, with a temporary Flower that has {@code flowType}
   * {@link #registerFlowWithDependencies registered with its dependencies}; the diagram is a {@code
   * ```mermaid} Markdown block. E.g. to print the diagram of a Flow, add to its class:
   *
   * <pre>{@code
   * public static void main(String[] args) {
   *   System.out.println(com.flower.engine.Flower.buildMermaidGraph(java.lang.invoke.MethodHandles.lookup().lookupClass()));
   * }
   * }</pre>
   *
   * <p>The temporary Flower never runs Flows, so it doesn't bind {@code @State(init = Init.INJECTED)} fields to DI
   * profiles: diagrams of Flows using Dependency Injection need no DI profiles registered.
   */
  public static String buildMermaidGraph(Class<?> flowType) {
    return buildMermaidGraph(flowType, MermaidOptions.DEFAULT);
  }

  /** {@link #buildMermaidGraph(Class)} with the given diagram options. */
  public static String buildMermaidGraph(Class<?> flowType, MermaidOptions options) {
    Flower flower = new Flower();
    try {
      flower.flowConfigurationRepo.skipDependencyInjectionForDiagrams();
      flower.registerFlowWithDependencies(flowType);
      flower.initialize();
      return flower.getFlowExec(flowType).buildMermaidGraph(false, options);
    } finally {
      flower.shutdownScheduler();
    }
  }

  // TODO: Global function containers can't be generic, but global functions CAN be generic
  @Override
  public void registerGlobalFunctions(final Class<?> globalFunctionContainer) {
    configure(
        "Global Functions",
        () -> {
          if (globalFunctionContainer.getTypeParameters().length > 0)
            throw new IllegalStateException(
                String.format(
                    "Global function container class can't be generic, even though Global Functions can: type [%s]",
                    globalFunctionContainer));
          flowConfigurationRepo.registerGlobalFunctionContainer(globalFunctionContainer);
        });
  }

  // TODO: Event Profile CAN'T be generic, because it's flow-agnostic and can't have different
  //  generics for different flows to support @InFromFlow, @OutFromFlow, @InOutFromFlow
  //  Therefore, Event functions also CAN'T be generic
  @Override
  public void registerEventProfile(final Class<?> eventProfileContainer) {
    configure(
        "EventProfiles",
        () -> {
          checkNotGeneric(eventProfileContainer);
          flowConfigurationRepo.registerEventProfileContainer(eventProfileContainer);
        });
  }

  // TODO: Event Profile CAN'T be generic, because it's flow-agnostic and can't have different
  //  generics for different flows to support @InFromFlow, @OutFromFlow, @InOutFromFlow
  //  Therefore, Event functions also CAN'T be generic
  @Override
  public void registerEventProfile(final Class<?> eventProfileContainer, boolean isDefault) {
    configure(
        "EventProfiles",
        () -> {
          checkNotGeneric(eventProfileContainer);
          flowConfigurationRepo.registerEventProfileContainer(eventProfileContainer, isDefault);
        });
  }

  @Override
  public <P> void registerEventProfile(
      final Class<P> eventProfileContainer, boolean isDefault, Supplier<P> stateFactory) {
    Objects.requireNonNull(stateFactory, "stateFactory");
    configure(
        "EventProfiles",
        () -> {
          checkNotGeneric(eventProfileContainer);
          flowConfigurationRepo.registerEventProfileContainer(eventProfileContainer, isDefault, stateFactory);
        });
  }

  static void checkNotGeneric(Class<?> eventProfileContainer) {
    if (eventProfileContainer.getTypeParameters().length > 0)
      throw new IllegalStateException(
          String.format(
              "Event Profile container can't be generic: type [%s]", eventProfileContainer));
  }

  @Override
  public <P> P newEventProfileState(Class<P> eventProfileContainer) {
    EventProfileContainerRecord record;
    // Registration may run on another thread; the state factory is user code, so it runs outside the lock
    synchronized (configurationLock) {
      record = flowConfigurationRepo.getEventProfileContainer(eventProfileContainer);
    }
    if (record == null) {
      throw new IllegalStateException(
          String.format("EventProfile [%s] isn't registered", eventProfileContainer.getName()));
    }
    return eventProfileContainer.cast(
        FlowCallContext.newEventProfileState(eventProfileContainer, record.stateFactory));
  }

  @Override
  public void registerConfigurationValidator(FlowerConfigurationValidator validator) {
    Objects.requireNonNull(validator, "validator");
    configure("configuration validators", () -> configurationValidators.add(validator));
  }

  /** Runs a structural registration, if initialize() hasn't been called yet. */
  private void configure(String what, Runnable registration) {
    synchronized (configurationLock) {
      checkConfiguring(what, lifecycle);
      registration.run();
    }
  }

  private static void checkConfiguring(String what, Lifecycle observed) {
    if (observed != Lifecycle.CONFIGURING) {
      throw new IllegalStateException(
          String.format(
              "Register %s before initialize(): the engine's configuration is frozen once initialize() is called, "
                  + "and %s",
              what, describeLifecycle(observed)));
    }
  }

  private static String describeLifecycle(Lifecycle observed) {
    switch (observed) {
      case CONFIGURING:
        return "initialize() hasn't been called";
      case INITIALIZING:
        return "initialize() is in progress";
      case INITIALIZED:
        return "the engine is already initialized";
      case FAILED:
        return "initialize() has failed: create a new engine";
      default:
        throw new IllegalStateException("Unknown lifecycle state: " + observed);
    }
  }

  /**
   * One-shot: a second call fails, whether the first one succeeded, failed, or is still in progress (e.g. called
   * again from a configuration validator).
   */
  @Override
  public void initialize() {
    synchronized (configurationLock) {
      Lifecycle observed = lifecycle;
      if (observed != Lifecycle.CONFIGURING) {
        throw new IllegalStateException("initialize() can be called only once, and " + describeLifecycle(observed));
      }
      lifecycle = Lifecycle.INITIALIZING;
    }
    try {
      flowConfigurationRepo.initialize();
      flowRunner.initialize();
      FlowerConfiguration configuration =
          new FlowerConfiguration() {
            @Override
            public Set<Class<?>> getFlowTypes() {
              return flowRunner.getFlowTypes();
            }

            @Override
            public Set<Class<?>> getEventProfiles(Class<?> flowType) {
              return flowRunner.getEventProfiles(flowType);
            }
          };
      for (FlowerConfigurationValidator validator : configurationValidators) {
        validator.validate(configuration);
      }
    } catch (Throwable t) {
      lifecycle = Lifecycle.FAILED;
      throw t;
    } finally {
      // Startup-only: don't retain what validators capture
      configurationValidators.clear();
    }
    lifecycle = Lifecycle.INITIALIZED;
  }

  private void checkInitialized() {
    Lifecycle observed = lifecycle;
    if (observed != Lifecycle.INITIALIZED) {
      throw new IllegalStateException("Flower can't run Flows: " + describeLifecycle(observed));
    }
  }

  @Override
  public <T> FlowExec<T> getFlowExec(Class<T> flowType) {
    checkInitialized();
    return flowRunner.getFlowExec(flowType);
  }

  /**
   * Starts Flows of {@code flowType} at a given point of their execution, e.g. to debug a Flow from a
   * hand-made state. See {@link FlowResume}.
   */
  @Override
  public <T> FlowResumer<T> getFlowResumer(Class<T> flowType) {
    checkInitialized();
    return flowRunner.getFlowResumer(flowType);
  }

  @Override
  public Set<Class<?>> getFlowTypes() {
    checkInitialized();
    return flowRunner.getFlowTypes();
  }

  @Override
  public Set<Class<?>> getEventProfiles(Class<?> flowType) {
    checkInitialized();
    return flowRunner.getEventProfiles(flowType);
  }

  @Override
  public void shutdownScheduler() {
    scheduler.shutdownNow();
  }
}
