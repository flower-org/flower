package com.flower.engine.runner.event;

import com.flower.anno.event.EventType;
import com.flower.engine.runner.state.StateAccessConfig;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.annotation.Nullable;

public class EventProfileForFlowTypeCallContext {
  final Class<?> eventProfileContainerType;
  final String eventProfileName;
  // TODO: add concurrency info
  final Map<EventType, EventFunctions> eventFunctionsByType;
  final StateAccessConfig eventProfileStateAccessConfig;
  /** Creates the EventProfile's state for each Flow; null - its no-arg constructor. */
  @Nullable final Supplier<?> stateFactory;

  public EventProfileForFlowTypeCallContext(
      String eventProfileName,
      Class<?> eventProfileContainerType,
      @Nullable Supplier<?> stateFactory,
      Map<EventType, List<EventFunction>> eventFunctionsByType,
      StateAccessConfig eventProfileStateAccessConfig,
      StateAccessConfig flowStateAccessConfig) {
    this.eventProfileName = eventProfileName;
    this.eventProfileContainerType = eventProfileContainerType;
    this.stateFactory = stateFactory;
    this.eventProfileStateAccessConfig = eventProfileStateAccessConfig;

    this.eventFunctionsByType = new HashMap<>();
    for (Map.Entry<EventType, List<EventFunction>> entry : eventFunctionsByType.entrySet()) {
      EventType entryType = entry.getKey();
      List<EventFunction> functions = entry.getValue();

      this.eventFunctionsByType.put(
          entryType,
          new EventFunctions(eventProfileStateAccessConfig, flowStateAccessConfig, functions));
    }
  }

  public @Nullable EventFunctions getFunctionsForEventType(EventType eventType) {
    return eventFunctionsByType.get(eventType);
  }

  @Nullable
  public Supplier<?> getStateFactory() {
    return stateFactory;
  }

  public String getEventProfileName() {
    return eventProfileName;
  }

  public Class<?> getEventProfileContainerType() {
    return eventProfileContainerType;
  }

  public StateAccessConfig getEventProfileStateAccessConfig() {
    return eventProfileStateAccessConfig;
  }

  public Map<EventType, EventFunctions> getEventFunctionsByType() {
    return eventFunctionsByType;
  }
}
