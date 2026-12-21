package com.flower.engine.configuration;

import java.util.function.Supplier;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.google.common.collect.ImmutableList;
import java.lang.annotation.AnnotationFormatError;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import org.apache.commons.lang3.StringUtils;

public class FlowConfigurationRepo {
  private final Map<Class<?>, FlowTypeRecord> flowTypeByClass;
  private final Map<String, FlowTypeRecord> flowTypeByName;

  private final Map<Class<?>, GlobalFunctionContainerRecord> globalFunctionContainerByClass;
  private final Map<String, GlobalFunctionContainerRecord> globalFunctionContainerByName;

  private final Map<Class<?>, EventProfileContainerRecord> eventProfileContainerByClass;
  private final Map<Class<?>, String> eventProfileContainerNameByClass;
  private final Map<String, EventProfileContainerRecord> eventProfileContainerByName;

  private final List<Class<?>> defaultEventProfiles;

  private final Map<Class<?>, DependencyInjectionProfileRecord> dependencyInjectionProfileByType;
  private final List<Class<?>> defaultDependencyInjectionProfiles;
  /** Set by {@link #initialize()}: the engine then has bound DI profiles to Flows, and won't rebind them. */
  private boolean initialized;
  /** False for an engine that only builds diagrams: its Flows never run, so they aren't bound to DI profiles. */
  private boolean bindsDependencyInjection = true;

  public FlowConfigurationRepo() {
    flowTypeByClass = new HashMap<>();
    flowTypeByName = new HashMap<>();
    globalFunctionContainerByClass = new HashMap<>();
    globalFunctionContainerByName = new HashMap<>();
    eventProfileContainerByClass = new HashMap<>();
    eventProfileContainerByName = new HashMap<>();
    eventProfileContainerNameByClass = new HashMap<>();
    defaultEventProfiles = new ArrayList<>();
    dependencyInjectionProfileByType = new LinkedHashMap<>();
    defaultDependencyInjectionProfiles = new ArrayList<>();
  }

  /**
   * Register a Dependency Injection profile. Re-resolves the INJECTED fields of the Flows and EventProfiles
   * registered so far, as a new default profile may collide with their providers; if one fails, the profile
   * isn't registered.
   *
   * @param type DI profile type, the key of {@code @Inject}
   * @param instance the shared instance
   * @param isDefault true - attached to every Flow and EventProfile, unless disabled
   * @throws IllegalStateException after {@link #initialize()}, which binds DI profiles to Flows once
   */
  public void registerDependencyInjectionProfile(Class<?> type, Object instance, boolean isDefault) {
    if (initialized)
      throw new IllegalStateException(
          "Register DI profiles before initialize(): Flows and EventProfiles are already bound to their DI "
              + "profiles. DI profile type: ["
              + type.getName()
              + "]");
    if (dependencyInjectionProfileByType.containsKey(type))
      throw new IllegalStateException("Duplicate DI profile type: [" + type.getName() + "]");
    DependencyInjectionProfileRecord record = new DependencyInjectionProfileRecord(type, instance, isDefault);

    Map<Class<?>, DependencyInjectionProfileRecord> profiles = new LinkedHashMap<>(dependencyInjectionProfileByType);
    profiles.put(type, record);
    List<Class<?>> defaults = new ArrayList<>(defaultDependencyInjectionProfiles);
    if (isDefault) defaults.add(type);

    Map<FlowTypeRecord, Map<String, InjectionBinding>> flowBindings = new HashMap<>();
    for (FlowTypeRecord flow : flowTypeByClass.values()) {
      flowBindings.put(flow, resolveFlowInjection(flow.flowType, flow.flowTypeName, profiles, defaults));
    }
    Map<EventProfileContainerRecord, Map<String, InjectionBinding>> eventProfileBindings = new HashMap<>();
    for (EventProfileContainerRecord eventProfile : eventProfileContainerByClass.values()) {
      eventProfileBindings.put(
          eventProfile,
          resolveEventProfileInjection(
              eventProfile.eventProfileContainerType, eventProfile.eventProfileName, profiles, defaults));
    }

    dependencyInjectionProfileByType.put(type, record);
    if (isDefault) defaultDependencyInjectionProfiles.add(type);
    flowBindings.forEach((flow, bindings) -> flow.injectionBindings = bindings);
    eventProfileBindings.forEach((eventProfile, bindings) -> eventProfile.injectionBindings = bindings);
  }

  /**
   * For an engine that only builds diagrams, e.g. {@code Flower.buildMermaidGraph}: Flows and EventProfiles registered
   * afterwards aren't bound to DI profiles, so their INJECTED fields need no DI profiles registered. Their Flows
   * must never run: INJECTED fields would stay null. Call before registering anything.
   */
  public void skipDependencyInjectionForDiagrams() {
    if (!flowTypeByClass.isEmpty() || !eventProfileContainerByClass.isEmpty())
      throw new IllegalStateException("Skip DI before registering FlowTypes or EventProfiles");
    bindsDependencyInjection = false;
  }

  Map<String, InjectionBinding> resolveFlowInjection(
      Class<?> flowType,
      String flowTypeName,
      Map<Class<?>, DependencyInjectionProfileRecord> profiles,
      List<Class<?>> defaults) {
    if (!bindsDependencyInjection) return Map.of();
    return DependencyInjectionResolver.resolve(
        flowType, true, String.format("Flow [%s]", flowTypeName), profiles, defaults);
  }

  Map<String, InjectionBinding> resolveEventProfileInjection(
      Class<?> eventProfileType,
      String eventProfileName,
      Map<Class<?>, DependencyInjectionProfileRecord> profiles,
      List<Class<?>> defaults) {
    if (!bindsDependencyInjection) return Map.of();
    return DependencyInjectionResolver.resolve(
        eventProfileType, false, String.format("EventProfile [%s]", eventProfileName), profiles, defaults);
  }

  /**
   * Register Global Function Container
   *
   * @param globalFunctionContainerType Global Function Container class
   */
  public void registerGlobalFunctionContainer(final Class<?> globalFunctionContainerType) {
    if (!globalFunctionContainerType.isAnnotationPresent(GlobalFunctionContainer.class))
      throw new AnnotationFormatError(
          "Global Function Container must be annotated with @GlobalFunctionContainer");

    GlobalFunctionContainer annotation =
        globalFunctionContainerType.getAnnotation(GlobalFunctionContainer.class);
    String globalFunctionContainerName = annotation.name();
    if (globalFunctionContainerName.trim().equals(""))
      globalFunctionContainerName = globalFunctionContainerType.getCanonicalName();

    if (globalFunctionContainerByClass.containsKey(globalFunctionContainerType))
      throw new IllegalStateException("Duplicate GlobalFunctionContainer type: [" + globalFunctionContainerType + "]");//???
    if (globalFunctionContainerByName.containsKey(globalFunctionContainerName))
      throw new IllegalStateException(
          "Duplicate Global Function Container name: ["
              + globalFunctionContainerName
              + "] type1 ["
              + globalFunctionContainerByName.get(globalFunctionContainerName)
                  .globalFunctionContainerType
              + "] type2 ["
              + globalFunctionContainerType
              + "]");

    GlobalFunctionContainerRecord globalFunctionContainerRecord =
        new GlobalFunctionContainerRecord(
            globalFunctionContainerType, annotation, globalFunctionContainerName);

    globalFunctionContainerByClass.put(globalFunctionContainerType, globalFunctionContainerRecord);
    globalFunctionContainerByName.put(globalFunctionContainerName, globalFunctionContainerRecord);
  }

  /**
   * Register a FlowType, and the FlowTypes, Event Profile Containers and Global Function Containers it
   * refers to, recursively (see {@link FlowDependencies}). Types already registered are skipped.
   *
   * @param flowType FlowType class
   */
  public void registerFlowTypeWithDependencies(final Class<?> flowType) {
    if (!flowType.isAnnotationPresent(FlowType.class))
      throw new AnnotationFormatError("FlowType must be annotated with @FlowType");

    Deque<Class<?>> toVisit = new ArrayDeque<>();
    toVisit.push(flowType);
    Set<Class<?>> visited = new HashSet<>();
    while (!toVisit.isEmpty()) {
      Class<?> type = toVisit.pop();
      if (!visited.add(type)) continue;

      if (type.isAnnotationPresent(FlowType.class) && !flowTypeByClass.containsKey(type))
        registerFlowType(type);
      if (type.isAnnotationPresent(EventProfileContainer.class)
          && !eventProfileContainerByClass.containsKey(type)) registerEventProfileContainer(type);
      if (type.isAnnotationPresent(GlobalFunctionContainer.class)
          && !globalFunctionContainerByClass.containsKey(type))
        registerGlobalFunctionContainer(type);

      toVisit.addAll(FlowDependencies.referencedBy(type));
    }
  }

  /**
   * Register a FlowType
   *
   * @param flowType FlowType class
   */
  public void registerFlowType(final Class<?> flowType) {
    if (!flowType.isAnnotationPresent(FlowType.class))
      throw new AnnotationFormatError("FlowType must be annotated with @FlowType");

    FlowType annotation = flowType.getAnnotation(FlowType.class);
    String flowTypeName = annotation.name();
    if (flowTypeName.trim().equals("")) flowTypeName = flowType.getCanonicalName();
    Class<?> parentFlowType = annotation.extendz() == void.class ? null : annotation.extendz();

    if (flowTypeByClass.containsKey(flowType))
      throw new IllegalStateException("Duplicate FlowType: [" + flowType + "]");
    if (flowTypeByName.containsKey(flowTypeName))
      throw new IllegalStateException(
          "Duplicate Flow name: ["
              + flowTypeName
              + "] type1 ["
              + flowTypeByName.get(flowTypeName).flowType
              + "] type2 ["
              + flowType
              + "]");

    FlowTypeRecord flowTypeRecord =
        new FlowTypeRecord(flowType, annotation, flowTypeName, parentFlowType, eventProfileContainerNameByClass);
    flowTypeRecord.injectionBindings =
        resolveFlowInjection(
            flowType, flowTypeName, dependencyInjectionProfileByType, defaultDependencyInjectionProfiles);

    flowTypeByClass.put(flowType, flowTypeRecord);
    flowTypeByName.put(flowTypeName, flowTypeRecord);
  }

  /**
   * Register Event Profile Container
   *
   * @param eventProfileContainerType Event Profile Container class
   */
  public void registerEventProfileContainer(final Class<?> eventProfileContainerType) {
    registerEventProfileContainer(eventProfileContainerType, false);
  }

  /**
   * Register Event Profile Container
   *
   * @param eventProfileContainerType Event Profile Container class
   * @param isDefault true - use as default Event Profile for all Flows
   */
  public void registerEventProfileContainer(
      final Class<?> eventProfileContainerType, boolean isDefault) {
    registerEventProfileContainer(eventProfileContainerType, isDefault, null);
  }

  /**
   * Register Event Profile Container
   *
   * @param eventProfileContainerType Event Profile Container class
   * @param isDefault true - use as default Event Profile for all Flows
   * @param stateFactory creates the EventProfile's state for each Flow; null - its no-arg constructor
   */
  public void registerEventProfileContainer(
      final Class<?> eventProfileContainerType, boolean isDefault, @Nullable Supplier<?> stateFactory) {
    if (!eventProfileContainerType.isAnnotationPresent(EventProfileContainer.class))
      throw new AnnotationFormatError(
          "Event Profile Container must be annotated with @EventProfileContainer");

    EventProfileContainer annotation =
        eventProfileContainerType.getAnnotation(EventProfileContainer.class);
    String eventProfileName = annotation.name();
    if (eventProfileName.trim().equals(""))
      eventProfileName = eventProfileContainerType.getCanonicalName();

    if (eventProfileContainerByClass.containsKey(eventProfileContainerType))
      throw new IllegalStateException(
          "Duplicate EventProfileContainer type: [" + eventProfileContainerType + "]");

    if (eventProfileContainerByName.containsKey(eventProfileName))
      throw new IllegalStateException(
          "Duplicate EventProfileContainer name: ["
              + eventProfileName
              + "] type1 ["
              + eventProfileContainerByName.get(eventProfileName).eventProfileContainerType
              + "] type2 ["
              + eventProfileContainerType
              + "]");

    EventProfileContainerRecord eventProfileContainerRecord =
        new EventProfileContainerRecord(
            eventProfileContainerType, annotation, eventProfileName, stateFactory);
    eventProfileContainerRecord.injectionBindings =
        resolveEventProfileInjection(
            eventProfileContainerType,
            eventProfileName,
            dependencyInjectionProfileByType,
            defaultDependencyInjectionProfiles);

    eventProfileContainerByClass.put(eventProfileContainerType, eventProfileContainerRecord);
    eventProfileContainerByName.put(eventProfileName, eventProfileContainerRecord);
    eventProfileContainerNameByClass.put(eventProfileContainerType, eventProfileName);

    if (isDefault) defaultEventProfiles.add(eventProfileContainerType);
  }

  public void initialize() {
    initialized = true;
    ImmutableList<FlowTypeRecord> flowTypes = ImmutableList.copyOf(flowTypeByName.values());

    // TODO: Topological sort implementation can be improved?
    int numberUninitialized;
    do {
      numberUninitialized = 0;

      for (FlowTypeRecord flowTypeRecord : flowTypes) {
        if (!flowTypeRecord.isInitialized()) {
          Optional<Class<?>> parentFlowTypeOpt = flowTypeRecord.parentFlowType;

          if (!parentFlowTypeOpt.isPresent()) {
            flowTypeRecord.initialize(null);
          } else {
            Class<?> parentFlowType = parentFlowTypeOpt.get();
            FlowTypeRecord parentFlow = flowTypeByClass.get(parentFlowType);
            if (parentFlow == null) {
              throw new IllegalStateException(
                  String.format(
                      "FlowSuperType not found. FlowType: %s; FlowSuperType: %s.",
                      flowTypeRecord.flowTypeName, parentFlowType));
            } else {
              if (parentFlow.isInitialized()) {
                flowTypeRecord.initialize(parentFlow);
              } else {
                numberUninitialized += 1;
              }
            }
          }
        }
      }
    } while (numberUninitialized != 0);

    for (GlobalFunctionContainerRecord globalFunctionContainerRecord :
        globalFunctionContainerByClass.values()) {
      globalFunctionContainerRecord.initialize();
    }

    for (EventProfileContainerRecord eventProfileContainerRecord :
        eventProfileContainerByName.values()) {
      eventProfileContainerRecord.initialize();
    }
  }

  @Nullable
  public FlowTypeRecord getFlow(Class<?> flowClass) {
    return flowTypeByClass.get(flowClass);
  }

  public Collection<FlowTypeRecord> getFlowTypes() {
    return flowTypeByName.values();
  }

  public Collection<GlobalFunctionContainerRecord> getGlobalFunctionContainers() {
    return globalFunctionContainerByClass.values();
  }

  /** The registered EventProfile of this type, or null. */
  @Nullable
  public EventProfileContainerRecord getEventProfileContainer(Class<?> eventProfileContainerType) {
    return eventProfileContainerByClass.get(eventProfileContainerType);
  }

  public Collection<EventProfileContainerRecord> getEventProfileContainers() {
    return eventProfileContainerByName.values();
  }

  public List<Class<?>> getDefaultEventProfiles() {
    return defaultEventProfiles;
  }
}
