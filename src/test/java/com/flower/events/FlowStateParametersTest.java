package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventCall;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.flow.State;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.events.EventProfileStates;
import com.flower.anno.params.events.FlowInfo;
import com.flower.anno.params.events.FlowState;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowInfoPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.lang.annotation.AnnotationFormatError;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

public class FlowStateParametersTest {
  /** What a FINALIZER saw at one Event. */
  static final class Seen {
    final EventType event;
    final Object flowState;
    final Map<Class<?>, Object> eventProfileStates;
    final boolean mapIsUnmodifiable;
    /** The counter profile's state when the FINALIZER ran: the object itself keeps changing. */
    @Nullable final String counterLastEvent;

    Seen(
        EventType event,
        Object flowState,
        Map<Class<?>, Object> eventProfileStates,
        boolean mapIsUnmodifiable,
        @Nullable String counterLastEvent) {
      this.event = event;
      this.flowState = flowState;
      this.eventProfileStates = eventProfileStates;
      this.mapIsUnmodifiable = mapIsUnmodifiable;
      this.counterLastEvent = counterLastEvent;
    }
  }

  /** Event Functions are static, so what they see is recorded by Flow id: each test reads only its own Flows. */
  static final Map<String, List<Seen>> SEEN = new ConcurrentHashMap<>();

  static void record(FlowInfoPrm flow, EventType event, Object flowState, Map<Class<?>, Object> eventProfileStates) {
    boolean unmodifiable;
    try {
      eventProfileStates.put(String.class, "x");
      unmodifiable = false;
    } catch (UnsupportedOperationException e) {
      unmodifiable = true;
    }
    FS_CounterProfile counter = (FS_CounterProfile) eventProfileStates.get(FS_CounterProfile.class);
    SEEN.computeIfAbsent(flow.flowId().toString(), id -> Collections.synchronizedList(new ArrayList<>()))
        .add(
            new Seen(
                event,
                flowState,
                Map.copyOf(eventProfileStates),
                unmodifiable,
                counter == null ? null : counter.lastEvent));
  }

  /** Runs {@code test} with a new engine, and shuts it down afterwards. */
  static void withFlower(ThrowingConsumer<Flower> test) throws Exception {
    Flower flower = new Flower();
    try {
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @FunctionalInterface
  interface ThrowingConsumer<T> {
    void accept(T t) throws Exception;
  }

  static void assertInitializeFails(Flower flower, Class<? extends Throwable> type, String message) {
    Throwable e = assertThrows(type, flower::initialize);
    assertTrue(e.getMessage().contains(message), e.getMessage());
  }

  @Test
  void finalizerSeesLiveFlowStateAndAllEventProfileStatesAtEveryEvent() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_Flow.class);
      flower.registerEventProfile(FS_ReaderProfile.class);
      flower.registerEventProfile(FS_CounterProfile.class);
      flower.initialize();

      FS_Flow flow = new FS_Flow();
      FlowFuture<FS_Flow> future = flower.getFlowExec(FS_Flow.class).runFlow(flow);
      assertSame(flow, future.getFuture().get());

      EnumSet<EventType> events = EnumSet.noneOf(EventType.class);
      for (Seen seen : SEEN.get(future.getFlowId().toString())) {
        events.add(seen.event);
        assertSame(flow, seen.flowState, seen.event.name());
        assertEquals(2, seen.eventProfileStates.size(), seen.event.name());
        assertTrue(seen.eventProfileStates.get(FS_ReaderProfile.class) instanceof FS_ReaderProfile);
        assertTrue(seen.eventProfileStates.get(FS_CounterProfile.class) instanceof FS_CounterProfile);
        // The counter's SYNCHRONIZED update for the same Event is already done when the FINALIZER runs
        assertEquals(seen.event.name(), seen.counterLastEvent);
        assertTrue(seen.mapIsUnmodifiable, seen.event.name());
      }
      assertEquals(EnumSet.complementOf(EnumSet.of(EventType.FLOW_EXCEPTION)), events);
    });
  }

  @Test
  void typedFlowStateAcceptsTheFlowType() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_TypedFlow.class);
      flower.registerEventProfile(FS_TypedProfile.class);
      flower.initialize();

      FS_TypedFlow flow = new FS_TypedFlow();
      flower.getFlowExec(FS_TypedFlow.class).runFlow(flow).getFuture().get();
      assertEquals("typed", flow.seenBy);
    });
  }

  @Test
  void typedFlowStateRejectsOtherFlowTypes() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_OtherFlow.class);
      flower.registerEventProfile(FS_TypedProfile.class);
      assertInitializeFails(flower, IllegalStateException.class, "@FlowState parameter type must be the Flow's type");
    });
  }

  @Test
  void flowStateOnlyInFinalizers() throws Exception {
    for (Class<?> profile : List.of(FS_NonBlockingFlowStateProfile.class, FS_SynchronizedFlowStateProfile.class)) {
      withFlower(flower -> {
        flower.registerFlow(FS_BareFlow.class);
        flower.registerEventProfile(profile, true);
        assertInitializeFails(
            flower, IllegalStateException.class, "@FlowState/@EventProfileStates are only allowed with [FINALIZER]");
      });
    }
  }

  @Test
  void eventProfileStatesOnlyInFinalizers() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_BareFlow.class);
      flower.registerEventProfile(FS_BlockingProfileStatesProfile.class, true);
      assertInitializeFails(
          flower, IllegalStateException.class, "@FlowState/@EventProfileStates are only allowed with [FINALIZER]");
    });
  }

  @Test
  void eventProfileStatesMustBeAMap() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_BareFlow.class);
      flower.registerEventProfile(FS_WrongTypeProfileStatesProfile.class, true);
      assertInitializeFails(flower, AnnotationFormatError.class, "should be of type java.util.Map");
    });
  }

  @Test
  void eventCallsCanUseGenericMapsAndNarrowFlowState() throws Exception {
    withFlower(flower -> {
      flower.registerGlobalFunctions(FS_GlobalFunctions.class);
      flower.registerFlow(FS_CallFlow.class);
      flower.registerEventProfile(FS_CallProfile.class);
      flower.initialize();

      FS_CallFlow flow = new FS_CallFlow();
      FlowFuture<FS_CallFlow> future = flower.getFlowExec(FS_CallFlow.class).runFlow(flow);
      future.getFuture().get();
      List<Seen> seen = SEEN.get(future.getFlowId().toString());
      assertEquals(1, seen.size());
      assertSame(flow, seen.get(0).flowState);
      assertEquals(Set.of(FS_CallProfile.class), seen.get(0).eventProfileStates.keySet());
    });
  }

  @Test
  void eventCallCantWidenFlowState() throws Exception {
    withFlower(flower -> {
      flower.registerGlobalFunctions(FS_NarrowGlobalFunctions.class);
      flower.registerFlow(FS_WideningCallFlow.class);
      flower.registerEventProfile(FS_WideningCallProfile.class);
      assertInitializeFails(
          flower,
          IllegalStateException.class,
          "@FlowState Call parameter type must be the Global Function's parameter type or a subtype");
    });
  }

  @Test
  void eventProfileStatesGenericArgumentsMustFit() throws Exception {
    for (Class<?> profile : List.of(FS_WildcardMapProfile.class, FS_RawMapProfile.class)) {
      withFlower(flower -> {
        flower.registerFlow(FS_BareFlow.class);
        flower.registerEventProfile(profile, true);
        flower.initialize();
      });
    }
    withFlower(flower -> {
      flower.registerFlow(FS_BareFlow.class);
      flower.registerEventProfile(FS_WrongMapProfile.class, true);
      assertInitializeFails(flower, IllegalStateException.class, "must be able to hold a Map<Class<?>, Object>");
    });
  }

  @Test
  void flowStateGenericArgumentsMustFit() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_SupplierFlow.class);
      flower.registerEventProfile(FS_StringSupplierProfile.class);
      flower.initialize();
    });
    withFlower(flower -> {
      flower.registerFlow(FS_WrongSupplierFlow.class);
      flower.registerEventProfile(FS_IntegerSupplierProfile.class);
      assertInitializeFails(flower, IllegalStateException.class, "@FlowState parameter type must be the Flow's type");
    });
  }

  @Test
  void notAllowedInStepFunctions() throws Exception {
    withFlower(flower -> {
      flower.registerFlow(FS_StepWithFlowStateFlow.class);
      assertInitializeFails(flower, AnnotationFormatError.class, "@FlowState");
    });
  }
}

@FlowType(firstStep = "first")
@EventProfiles({FS_ReaderProfile.class, FS_CounterProfile.class})
class FS_Flow {
  @State @Nullable String unused;

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FS_Reader")
class FS_ReaderProfile {
  public FS_ReaderProfile() {}

  @EventFunction(
      types = {
        EventType.BEFORE_FLOW,
        EventType.AFTER_FLOW,
        EventType.BEFORE_STEP,
        EventType.AFTER_STEP,
        EventType.BEFORE_STEP_ITERATION,
        EventType.AFTER_STEP_ITERATION,
        EventType.BEFORE_EXEC,
        EventType.AFTER_EXEC,
        EventType.BEFORE_TRANSIT,
        EventType.AFTER_TRANSIT,
        EventType.FLOW_EXCEPTION
      },
      concurrency = Concurrency.FINALIZER,
      finalizerPriority = EventFunction.LAST)
  static void read(
      @EventInfo EventType event,
      @FlowInfo FlowInfoPrm flow,
      @FlowState Object flowState,
      @EventProfileStates Map<Class<?>, Object> eventProfileStates) {
    FlowStateParametersTest.record(flow, event, flowState, eventProfileStates);
  }
}

@EventProfileContainer(name = "FS_Counter")
class FS_CounterProfile {
  @State @Nullable String lastEvent;

  public FS_CounterProfile() {}

  @EventFunction(
      types = {
        EventType.BEFORE_FLOW,
        EventType.AFTER_FLOW,
        EventType.BEFORE_STEP,
        EventType.AFTER_STEP,
        EventType.BEFORE_STEP_ITERATION,
        EventType.AFTER_STEP_ITERATION,
        EventType.BEFORE_EXEC,
        EventType.AFTER_EXEC,
        EventType.BEFORE_TRANSIT,
        EventType.AFTER_TRANSIT
      },
      concurrency = Concurrency.SYNCHRONIZED)
  static void count(@EventInfo EventType event, @Out OutPrm<String> lastEvent) {
    lastEvent.setOutValue(event.name());
  }
}

@FlowType(firstStep = "first")
@EventProfiles({FS_TypedProfile.class})
class FS_TypedFlow {
  @State @Nullable String seenBy;

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({FS_TypedProfile.class})
class FS_OtherFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FS_Typed")
class FS_TypedProfile {
  public FS_TypedProfile() {}

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@FlowState FS_TypedFlow flow) {
    // Test only: shows the parameter is the live, typed Flow state. Event Functions must not do this.
    flow.seenBy = "typed";
  }
}

@FlowType(firstStep = "first")
class FS_BareFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FS_NonBlockingFlowState")
class FS_NonBlockingFlowStateProfile {
  public FS_NonBlockingFlowStateProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW)
  static void read(@FlowState Object flowState) {}
}

@EventProfileContainer(name = "FS_SynchronizedFlowState")
class FS_SynchronizedFlowStateProfile {
  public FS_SynchronizedFlowStateProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.SYNCHRONIZED)
  static void read(@FlowState Object flowState) {}
}

@EventProfileContainer(name = "FS_BlockingProfileStates")
class FS_BlockingProfileStatesProfile {
  public FS_BlockingProfileStatesProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.BLOCKING)
  static void read(@EventProfileStates Map<Class<?>, Object> eventProfileStates) {}
}

@EventProfileContainer(name = "FS_WrongTypeProfileStates")
class FS_WrongTypeProfileStatesProfile {
  public FS_WrongTypeProfileStatesProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@EventProfileStates List<Object> eventProfileStates) {}
}

@FlowType(firstStep = "first")
class FS_StepWithFlowStateFlow {
  @SimpleStepFunction
  static Transition first(@FlowState Object flowState, @Terminal Transition end) {
    return end;
  }
}

@GlobalFunctionContainer
class FS_GlobalFunctions {
  @GlobalFunction
  static void record(
      @FlowInfo FlowInfoPrm info, @FlowState Object flow, @EventProfileStates Map<Class<?>, Object> profiles) {
    FlowStateParametersTest.record(info, EventType.AFTER_FLOW, flow, profiles);
  }
}

@FlowType(firstStep = "first")
@EventProfiles({FS_CallProfile.class})
class FS_CallFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FS_Call")
class FS_CallProfile {
  public FS_CallProfile() {}

  // Narrows the Global Function's @FlowState Object to the Flow's type
  @EventCall(
      globalFunctionContainer = FS_GlobalFunctions.class,
      globalFunctionName = "record",
      types = EventType.AFTER_FLOW,
      concurrency = Concurrency.FINALIZER)
  static void record(
      @FlowInfo FlowInfoPrm info, @FlowState FS_CallFlow flow, @EventProfileStates Map<Class<?>, Object> profiles) {}
}

@EventProfileContainer(name = "FS_WildcardMap")
class FS_WildcardMapProfile {
  public FS_WildcardMapProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@EventProfileStates Map<?, ?> eventProfileStates) {}
}

@EventProfileContainer(name = "FS_RawMap")
class FS_RawMapProfile {
  public FS_RawMapProfile() {}

  @SuppressWarnings("rawtypes")
  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@EventProfileStates Map eventProfileStates) {}
}

@EventProfileContainer(name = "FS_WrongMap")
class FS_WrongMapProfile {
  public FS_WrongMapProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@EventProfileStates Map<String, Integer> eventProfileStates) {}
}

@FlowType(firstStep = "first")
@EventProfiles({FS_StringSupplierProfile.class})
class FS_SupplierFlow implements Supplier<String> {
  @Override
  public String get() {
    return "x";
  }

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({FS_IntegerSupplierProfile.class})
class FS_WrongSupplierFlow implements Supplier<String> {
  @Override
  public String get() {
    return "x";
  }

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FS_StringSupplier")
class FS_StringSupplierProfile {
  public FS_StringSupplierProfile() {}

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@FlowState Supplier<String> flow) {}
}

@EventProfileContainer(name = "FS_IntegerSupplier")
class FS_IntegerSupplierProfile {
  public FS_IntegerSupplierProfile() {}

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@FlowState Supplier<Integer> flow) {}
}

@GlobalFunctionContainer
class FS_NarrowGlobalFunctions {
  @GlobalFunction
  static void read(@FlowState FS_WideningCallFlow flow) {}
}

@FlowType(firstStep = "first")
@EventProfiles({FS_WideningCallProfile.class})
class FS_WideningCallFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "FS_WideningCall")
class FS_WideningCallProfile {
  public FS_WideningCallProfile() {}

  // Widens the Global Function's @FlowState FS_WideningCallFlow to Object: rejected
  @EventCall(
      globalFunctionContainer = FS_NarrowGlobalFunctions.class,
      globalFunctionName = "read",
      types = EventType.AFTER_FLOW,
      concurrency = Concurrency.FINALIZER)
  static void read(@FlowState Object flow) {}
}
