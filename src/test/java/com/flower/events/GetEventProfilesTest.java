package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.flower.anno.event.DisableEventProfiles;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.flow.FlowType;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowerEngine;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

public class GetEventProfilesTest {
  /** Runs {@code test} with a new engine, and shuts it down afterwards. */
  static void withFlower(Consumer<FlowerEngine> test) {
    FlowerEngine flower = new Flower();
    try {
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void listsListedAndDefaultProfilesMinusDisabled() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_PlainFlow.class, GEP_ListingFlow.class, GEP_NoDefaultsFlow.class, GEP_DisablingFlow.class);
          flower.registerEventProfile(GEP_Listed.class);
          flower.registerEventProfile(GEP_Default.class, true);
          flower.registerEventProfile(GEP_OtherDefault.class, true);
          flower.initialize();

          assertEquals(Set.of(GEP_Default.class, GEP_OtherDefault.class), flower.getEventProfiles(GEP_PlainFlow.class));
          assertEquals(
              Set.of(GEP_Listed.class, GEP_Default.class, GEP_OtherDefault.class),
              flower.getEventProfiles(GEP_ListingFlow.class));
          assertEquals(Set.of(GEP_Listed.class), flower.getEventProfiles(GEP_NoDefaultsFlow.class));
          assertEquals(Set.of(GEP_Default.class), flower.getEventProfiles(GEP_DisablingFlow.class));
        });
  }

  @Test
  void childFlowsInheritProfilesAndCanReEnableOrDropThem() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_ParentFlow.class, GEP_ChildFlow.class, GEP_IsolatedChildFlow.class);
          flower.registerEventProfile(GEP_Listed.class);
          flower.registerEventProfile(GEP_Default.class, true);
          flower.registerEventProfile(GEP_OtherDefault.class, true);
          flower.initialize();

          // The parent lists GEP_Listed and disables GEP_Default
          assertEquals(Set.of(GEP_Listed.class, GEP_OtherDefault.class), flower.getEventProfiles(GEP_ParentFlow.class));
          // The child inherits both, and re-enables GEP_Default by listing it
          assertEquals(
              Set.of(GEP_Listed.class, GEP_Default.class, GEP_OtherDefault.class),
              flower.getEventProfiles(GEP_ChildFlow.class));
          // disableAllExternal on the child: neither defaults nor the parent's profiles
          assertEquals(Set.of(), flower.getEventProfiles(GEP_IsolatedChildFlow.class));
        });
  }

  @Test
  void getFlowTypesIncludesDependencies() {
    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(GEP_ChildFlow.class);
          flower.initialize();

          // GEP_ParentFlow was registered as a dependency (@FlowType(extendz))
          assertEquals(Set.of(GEP_ChildFlow.class, GEP_ParentFlow.class), flower.getFlowTypes());
          assertThrows(UnsupportedOperationException.class, () -> flower.getFlowTypes().add(GEP_PlainFlow.class));
        });
  }

  @Test
  void getFlowTypesFailsBeforeInitialize() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_PlainFlow.class);
          assertThrows(IllegalStateException.class, flower::getFlowTypes);
        });
  }

  @Test
  void resultIsUnmodifiable() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_ListingFlow.class);
          flower.registerEventProfile(GEP_Listed.class);
          flower.initialize();

          assertThrows(
              UnsupportedOperationException.class,
              () -> flower.getEventProfiles(GEP_ListingFlow.class).add(GEP_Default.class));
        });
  }

  @Test
  void failsBeforeInitializeAndForUnregisteredFlows() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_PlainFlow.class);
          assertThrows(IllegalStateException.class, () -> flower.getEventProfiles(GEP_PlainFlow.class));

          flower.initialize();
          assertThrows(IllegalStateException.class, () -> flower.getEventProfiles(GEP_ListingFlow.class));
        });
  }
}

@FlowType(firstStep = "first")
class GEP_PlainFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({GEP_Listed.class})
class GEP_ListingFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({GEP_Listed.class})
@DisableEventProfiles(disableAllExternal = true)
class GEP_NoDefaultsFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@DisableEventProfiles({GEP_OtherDefault.class})
class GEP_DisablingFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({GEP_Listed.class})
@DisableEventProfiles({GEP_Default.class})
class GEP_ParentFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GEP_ParentFlow.class)
@EventProfiles({GEP_Default.class})
class GEP_ChildFlow extends GEP_ParentFlow {}

@FlowType(extendz = GEP_ParentFlow.class)
@DisableEventProfiles(disableAllExternal = true)
class GEP_IsolatedChildFlow extends GEP_ParentFlow {}

@EventProfileContainer(name = "GEP_Listed")
class GEP_Listed {
  public GEP_Listed() {}
}

@EventProfileContainer(name = "GEP_Default")
class GEP_Default {
  public GEP_Default() {}
}

@EventProfileContainer(name = "GEP_OtherDefault")
class GEP_OtherDefault {
  public GEP_OtherDefault() {}
}
