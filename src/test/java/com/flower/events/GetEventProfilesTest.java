package com.flower.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.DisableDefaultEventProfiles;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.events.FlowState;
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
  void childFlowsDontInheritProfilesOrDisables() {
    withFlower(
        flower -> {
          flower.registerFlow(
              GEP_ParentFlow.class, GEP_ChildFlow.class, GEP_PlainChildFlow.class, GEP_IsolatedChildFlow.class);
          flower.registerEventProfile(GEP_Listed.class);
          flower.registerEventProfile(GEP_Default.class, true);
          flower.registerEventProfile(GEP_OtherDefault.class, true);
          flower.initialize();

          // The parent lists GEP_Listed and disables GEP_Default
          assertEquals(Set.of(GEP_Listed.class, GEP_OtherDefault.class), flower.getEventProfiles(GEP_ParentFlow.class));
          // FlowSubTypes get neither the FlowSuperType's GEP_Listed nor its disable of GEP_Default
          assertEquals(
              Set.of(GEP_Default.class, GEP_OtherDefault.class), flower.getEventProfiles(GEP_PlainChildFlow.class));
          // Only what the child declares itself
          assertEquals(Set.of(GEP_Listed.class, GEP_OtherDefault.class), flower.getEventProfiles(GEP_ChildFlow.class));
          // all = true on the child: no defaults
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

  @Test
  void parentsDisableAllDoesntReachChildren() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_IsolatedParentFlow.class, GEP_ChildOfIsolatedFlow.class);
          flower.registerEventProfile(GEP_Default.class, true);
          flower.initialize();

          assertEquals(Set.of(), flower.getEventProfiles(GEP_IsolatedParentFlow.class));
          assertEquals(Set.of(GEP_Default.class), flower.getEventProfiles(GEP_ChildOfIsolatedFlow.class));
        });
  }

  @Test
  void disablingAProfileThatIsntADefaultHasNoEffect() {
    withFlower(
        flower -> {
          // GEP_OtherDefault isn't registered here, e.g. an engine without that default
          flower.registerFlow(GEP_DisablingFlow.class);
          flower.registerEventProfile(GEP_Default.class, true);
          flower.initialize();

          assertEquals(Set.of(GEP_Default.class), flower.getEventProfiles(GEP_DisablingFlow.class));
        });
  }

  @Test
  void abstractFlowsWithoutProfileAnnotationsAreAllowed() {
    withFlower(
        flower -> {
          flower.registerFlow(GEP_AbstractPlainFlow.class, GEP_ChildOfAbstractFlow.class);
          flower.registerEventProfile(GEP_Listed.class);
          flower.initialize();

          assertEquals(Set.of(GEP_Listed.class), flower.getEventProfiles(GEP_ChildOfAbstractFlow.class));
        });
  }

  @Test
  void abstractFlowsGetNoEventProfiles() {
    withFlower(
        flower -> {
          // The default only fits the concrete FlowSubType (@FlowState GEP_ConcreteChildFlow): binding it to the
          // abstract FlowSuperType would fail initialize()
          flower.registerFlow(GEP_AbstractPlainFlow.class, GEP_ConcreteChildFlow.class);
          flower.registerEventProfile(GEP_ConcreteChildStateProfile.class, true);
          flower.initialize();

          assertEquals(Set.of(), flower.getEventProfiles(GEP_AbstractPlainFlow.class));
          assertEquals(
              Set.of(GEP_ConcreteChildStateProfile.class), flower.getEventProfiles(GEP_ConcreteChildFlow.class));
          try {
            flower.getFlowExec(GEP_ConcreteChildFlow.class).runFlow(new GEP_ConcreteChildFlow()).getFuture().get();
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        });
  }

  @Test
  void rejectsInvalidProfileAnnotations() {
    assertInitializeFails(GEP_AbstractListingFlow.class, "Abstract FlowType can't have");
    assertInitializeFails(GEP_AbstractDisablingFlow.class, "Abstract FlowType can't have");
    assertInitializeFails(GEP_ListedAndDisabledFlow.class, "both in @EventProfiles and @DisableDefaultEventProfiles");
    assertInitializeFails(GEP_ValueAndAllFlow.class, "either value or all = true");
    assertInitializeFails(GEP_EmptyDisableFlow.class, "either value or all = true");
    assertInitializeFails(GEP_DisablesNonProfileFlow.class, "isn't an @EventProfileContainer");
  }

  static void assertInitializeFails(Class<?> flowType, String messagePart) {
    withFlower(
        flower -> {
          flower.registerFlow(flowType);
          flower.registerEventProfile(GEP_Default.class, true);
          IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
          assertTrue(e.getMessage().contains(messagePart), e.getMessage());
        });
  }
}

@FlowType(firstStep = "first")
@DisableDefaultEventProfiles(all = true)
class GEP_IsolatedParentFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GEP_IsolatedParentFlow.class)
class GEP_ChildOfIsolatedFlow extends GEP_IsolatedParentFlow {}

@FlowType(firstStep = "first")
abstract class GEP_AbstractPlainFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GEP_AbstractPlainFlow.class)
@EventProfiles({GEP_Listed.class})
@DisableDefaultEventProfiles(all = true)
class GEP_ChildOfAbstractFlow extends GEP_AbstractPlainFlow {}

@FlowType(extendz = GEP_AbstractPlainFlow.class)
class GEP_ConcreteChildFlow extends GEP_AbstractPlainFlow {}

@EventProfileContainer(name = "GEP_ConcreteChildStateProfile")
class GEP_ConcreteChildStateProfile {
  public GEP_ConcreteChildStateProfile() {}

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.FINALIZER)
  static void read(@FlowState GEP_ConcreteChildFlow flow) {}
}

@FlowType(firstStep = "first")
@EventProfiles({GEP_Listed.class})
abstract class GEP_AbstractListingFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@DisableDefaultEventProfiles({GEP_Default.class})
abstract class GEP_AbstractDisablingFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({GEP_Default.class})
@DisableDefaultEventProfiles({GEP_Default.class})
class GEP_ListedAndDisabledFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@DisableDefaultEventProfiles(value = {GEP_Default.class}, all = true)
class GEP_ValueAndAllFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@DisableDefaultEventProfiles
class GEP_EmptyDisableFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@DisableDefaultEventProfiles({String.class})
class GEP_DisablesNonProfileFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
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
@DisableDefaultEventProfiles(all = true)
class GEP_NoDefaultsFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@DisableDefaultEventProfiles({GEP_OtherDefault.class})
class GEP_DisablingFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({GEP_Listed.class})
@DisableDefaultEventProfiles({GEP_Default.class})
class GEP_ParentFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GEP_ParentFlow.class)
@EventProfiles({GEP_Listed.class})
@DisableDefaultEventProfiles({GEP_Default.class})
class GEP_ChildFlow extends GEP_ParentFlow {}

@FlowType(extendz = GEP_ParentFlow.class)
class GEP_PlainChildFlow extends GEP_ParentFlow {}

@FlowType(extendz = GEP_ParentFlow.class)
@DisableDefaultEventProfiles(all = true)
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
