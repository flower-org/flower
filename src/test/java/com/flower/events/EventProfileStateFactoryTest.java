package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.events.FlowInfo;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowInfoPrm;
import com.flower.conf.FlowResume;
import com.flower.conf.FlowerEngine;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

public class EventProfileStateFactoryTest {
  /** A per-engine dependency, e.g. a store. */
  static final class Recorder {
    final List<String> flowIds = Collections.synchronizedList(new ArrayList<>());
  }

  static FlowerEngine engine(Supplier<SF_Profile> factory) {
    FlowerEngine flower = new Flower();
    flower.registerFlow(SF_Flow.class);
    flower.registerEventProfile(SF_Profile.class, factory);
    flower.initialize();
    return flower;
  }

  /** Runs a Flow to completion; returns its id. */
  static String run(FlowerEngine flower) throws Exception {
    FlowFuture<SF_Flow> future = flower.getFlowExec(SF_Flow.class).runFlow(new SF_Flow());
    future.getFuture().get();
    return future.getFlowId().toString();
  }

  @Test
  void eachEngineGivesItsProfilesItsOwnDependency() throws Exception {
    Recorder recorder1 = new Recorder();
    Recorder recorder2 = new Recorder();
    AtomicInteger created = new AtomicInteger();
    FlowerEngine flower1 = engine(() -> {
      created.incrementAndGet();
      return new SF_Profile(recorder1);
    });
    FlowerEngine flower2 = engine(() -> new SF_Profile(recorder2));
    try {
      List<String> ids1 = List.of(run(flower1), run(flower1));
      List<String> ids2 = List.of(run(flower2), run(flower2));

      // A new state per Flow, each with its own engine's dependency
      assertEquals(2, created.get());
      assertEquals(ids1, recorder1.flowIds);
      assertEquals(ids2, recorder2.flowIds);
    } finally {
      flower1.shutdownScheduler();
      flower2.shutdownScheduler();
    }
  }

  @Test
  void newEventProfileStateUsesTheFactory() {
    Recorder recorder = new Recorder();
    AtomicInteger created = new AtomicInteger();
    FlowerEngine flower = engine(() -> {
      created.incrementAndGet();
      return new SF_Profile(recorder);
    });
    try {
      SF_Profile state = flower.newEventProfileState(SF_Profile.class);
      assertSame(recorder, state.recorder);
      assertEquals(1, created.get());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void withoutAFactoryTheNoArgConstructorIsUsedEvenIfPrivate() throws Exception {
    FlowerEngine flower = new Flower();
    try {
      flower.registerFlow(SF_PrivateCtorFlow.class);
      flower.registerEventProfile(SF_PrivateCtorProfile.class);
      flower.initialize();

      assertEquals("private", flower.newEventProfileState(SF_PrivateCtorProfile.class).createdBy);
      flower.getFlowExec(SF_PrivateCtorFlow.class).runFlow(new SF_PrivateCtorFlow()).getFuture().get();
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void newEventProfileStateFailsForUnregisteredOrUnconstructibleProfiles() {
    FlowerEngine flower = new Flower();
    try {
      flower.registerEventProfile(SF_NoNoArgCtorProfile.class);
      IllegalStateException unregistered =
          assertThrows(IllegalStateException.class, () -> flower.newEventProfileState(SF_PrivateCtorProfile.class));
      assertTrue(unregistered.getMessage().contains("isn't registered"), unregistered.getMessage());
      IllegalStateException noCtor =
          assertThrows(IllegalStateException.class, () -> flower.newEventProfileState(SF_NoNoArgCtorProfile.class));
      assertTrue(noCtor.getMessage().contains("needs a no-arg constructor"), noCtor.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void factoryExceptionsAreWrappedWithTheProfile() {
    IllegalArgumentException cause = new IllegalArgumentException("no store");
    FlowerEngine flower = engine(() -> {
      throw cause;
    });
    try {
      IllegalStateException e =
          assertThrows(IllegalStateException.class, () -> flower.newEventProfileState(SF_Profile.class));
      assertTrue(e.getMessage().contains("State factory of EventProfile [com.flower.events.SF_Profile] failed"), e.getMessage());
      assertSame(cause, e.getCause());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void factoryMustReturnExactlyTheProfileClass() {
    for (Supplier<SF_Profile> factory :
        List.<Supplier<SF_Profile>>of(() -> null, () -> new SF_ProfileSubclass(new Recorder()))) {
      FlowerEngine flower = engine(factory);
      try {
        ExecutionException e = assertThrows(ExecutionException.class, () -> run(flower));
        assertTrue(e.getCause() instanceof IllegalStateException, String.valueOf(e.getCause()));
        assertTrue(
            e.getCause().getMessage().contains("must return an instance of exactly that class"),
            e.getCause().getMessage());
      } finally {
        flower.shutdownScheduler();
      }
    }
  }

  @Test
  void resumeWithoutTheProfileStateUsesTheFactory() throws Exception {
    AtomicInteger created = new AtomicInteger();
    Recorder recorder = new Recorder();
    FlowerEngine flower = engine(() -> {
      created.incrementAndGet();
      return new SF_Profile(recorder);
    });
    try {
      flower.getFlowResumer(SF_Flow.class)
          .resume(FlowResume.after(EventType.BEFORE_FLOW, new SF_Flow()).build())
          .getFuture()
          .get();

      assertEquals(1, created.get());
      assertEquals(1, recorder.flowIds.size());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void resumedStateIsUsedAsIsWithoutTheFactory() throws Exception {
    AtomicInteger created = new AtomicInteger();
    Recorder recorder = new Recorder();
    FlowerEngine flower = engine(() -> {
      created.incrementAndGet();
      return new SF_Profile(recorder);
    });
    try {
      Recorder resumedRecorder = new Recorder();
      SF_Profile resumedState = new SF_Profile(resumedRecorder);
      flower.getFlowResumer(SF_Flow.class)
          .resume(FlowResume.after(EventType.BEFORE_FLOW, new SF_Flow()).eventProfileState(resumedState).build())
          .getFuture()
          .get();

      assertEquals(0, created.get());
      assertEquals(0, recorder.flowIds.size());
      // BEFORE_FLOW itself doesn't fire on resume; AFTER_FLOW does, with the given state
      assertEquals(1, resumedRecorder.flowIds.size());
    } finally {
      flower.shutdownScheduler();
    }
  }
}

@FlowType(firstStep = "first")
@EventProfiles({SF_Profile.class})
class SF_Flow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "SF_Profile")
class SF_Profile {
  /** Set by the state factory: a per-engine dependency, not Flow data. */
  @State final EventProfileStateFactoryTest.Recorder recorder;

  SF_Profile(EventProfileStateFactoryTest.Recorder recorder) {
    this.recorder = recorder;
  }

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.BLOCKING)
  static void record(@In EventProfileStateFactoryTest.Recorder recorder, @FlowInfo FlowInfoPrm flow) {
    recorder.flowIds.add(flow.flowId().toString());
  }
}

@FlowType(firstStep = "first")
@EventProfiles({SF_PrivateCtorProfile.class})
class SF_PrivateCtorFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "SF_PrivateCtorProfile")
class SF_PrivateCtorProfile {
  @State final String createdBy;

  private SF_PrivateCtorProfile() {
    this.createdBy = "private";
  }
}

@EventProfileContainer(name = "SF_NoNoArgCtorProfile")
class SF_NoNoArgCtorProfile {
  SF_NoNoArgCtorProfile(String unused) {}
}

class SF_ProfileSubclass extends SF_Profile {
  SF_ProfileSubclass(EventProfileStateFactoryTest.Recorder recorder) {
    super(recorder);
  }
}
