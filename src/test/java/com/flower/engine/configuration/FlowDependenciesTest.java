package com.flower.engine.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.DisableDefaultEventProfiles;
import com.flower.anno.event.EventCall;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepCall;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.functions.TransitFunction;
import com.flower.anno.params.step.FlowFactory;
import com.flower.anno.params.step.FlowRepo;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFactoryPrm;
import com.flower.conf.FlowRepoPrm;
import com.flower.conf.MermaidOptions;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.lang.annotation.AnnotationFormatError;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Flower.registerFlowWithDependencies and Flower.buildMermaidGraph(Class). */
public class FlowDependenciesTest {
  static void withFlower(Consumer<Flower> test) {
    Flower flower = new Flower();
    try {
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void registeringOnlyTheFlowIsNotEnough() {
    withFlower(
        flower -> {
          flower.registerFlow(FD_Parent.class);
          assertThrows(IllegalStateException.class, flower::initialize);
        });
  }

  @Test
  void registersEverythingTheFlowNeeds() {
    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(FD_Parent.class);
          flower.initialize();
          try {
            flower.getFlowExec(FD_Parent.class).runFlow(new FD_Parent()).getFuture().get(10, TimeUnit.SECONDS);
          } catch (Exception e) {
            throw new AssertionError(e);
          }
          // The FlowTypes of child Flows are registered too
          flower.getFlowExec(FD_Child.class);
          flower.getFlowExec(FD_RepoFlow.class);
        });
  }

  @Test
  void skipsTypesAlreadyRegistered() {
    withFlower(
        flower -> {
          flower.registerFlow(FD_Child.class);
          flower.registerGlobalFunctions(FD_Globals.class);
          flower.registerEventProfile(FD_Profile.class);
          flower.registerFlowWithDependencies(FD_Parent.class);
          flower.registerFlowWithDependencies(FD_Parent.class);
          flower.initialize();
        });
  }

  @Test
  void ignoresDisabledEventProfiles() {
    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(FD_Parent.class);
          // Would throw "Duplicate EventProfileContainer type" if registered as a dependency
          flower.registerEventProfile(FD_DisabledProfile.class);
        });
  }

  @Test
  void registersAFlowThatIsAlsoAGlobalFunctionContainer() {
    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(FD_SelfGlobalFlow.class);
          flower.initialize();
        });
  }

  @Test
  void rejectsNonFlows() {
    withFlower(
        flower ->
            assertThrows(AnnotationFormatError.class, () -> flower.registerFlowWithDependencies(FD_Globals.class)));
  }

  @Test
  void buildsMermaidGraphWithDependencies() {
    String graph = Flower.buildMermaidGraph(FD_Parent.class);

    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(FD_Parent.class);
          flower.initialize();
          assertEquals(flower.getFlowExec(FD_Parent.class).buildMermaidGraph(false), graph);
        });
    assertTrue(graph.startsWith("```mermaid"), graph);
    assertTrue(graph.contains("spawn"), graph);
  }

  @Test
  void registersSeveralFlows() {
    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(FD_Parent.class, FD_SelfGlobalFlow.class, FD_Child.class);
          flower.initialize();
          flower.getFlowExec(FD_SelfGlobalFlow.class);
        });
  }

  @Test
  void buildsMermaidGraphWithOptions() {
    MermaidOptions options = MermaidOptions.builder().eventProfiles(false).build();
    String graph = Flower.buildMermaidGraph(FD_Parent.class, options);

    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(FD_Parent.class);
          flower.initialize();
          assertEquals(flower.getFlowExec(FD_Parent.class).buildMermaidGraph(false, options), graph);
        });
  }

  // ---------------- FlowDependencies ----------------

  @Test
  void findsClassesInsideGenericTypes() {
    assertEquals(
        Set.of(FD_Child.class, FD_RepoFlow.class, FD_Globals.class, FD_Profile.class),
        FlowDependencies.referencedBy(FD_Types.class));
  }

  @Test
  void findsClassesInNestedAnnotationsAndSuperclasses() {
    assertEquals(Set.of(FD_Child.class, FD_RepoFlow.class), FlowDependencies.referencedBy(FD_AnnotatedSub.class));
  }
}

// ---------------- Engine fixtures ----------------

@GlobalFunctionContainer
class FD_Globals {
  @GlobalFunction
  static void work() {}
}

@GlobalFunctionContainer
class FD_EventGlobals {
  @GlobalFunction
  static void event() {}
}

@EventProfileContainer(name = "FD_Profile")
class FD_Profile {
  public FD_Profile() {}

  @EventCall(globalFunctionContainer = FD_EventGlobals.class, globalFunctionName = "event", types = EventType.BEFORE_FLOW)
  static void event() {}
}

@EventProfileContainer(name = "FD_DisabledProfile")
class FD_DisabledProfile {
  public FD_DisabledProfile() {}
}

@FlowType(firstStep = "step")
class FD_Child {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
class FD_RepoFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "spawn")
@EventProfiles({FD_Profile.class})
@DisableDefaultEventProfiles({FD_DisabledProfile.class})
class FD_Parent {
  @StepFunction(transit = "afterSpawn")
  static void spawn(
      @FlowFactory FlowFactoryPrm<FD_Child> children, @FlowRepo FlowRepoPrm<FD_RepoFlow> repo) {}

  @TransitFunction
  static Transition afterSpawn(@StepRef Transition global) {
    return global;
  }

  @StepCall(globalFunctionContainer = FD_Globals.class, globalFunctionName = "work", transit = "afterGlobal")
  static void global() {}

  @TransitFunction
  static Transition afterGlobal(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@GlobalFunctionContainer
class FD_SelfGlobalFlow {
  @GlobalFunction
  static void work() {}

  @StepCall(globalFunctionContainer = FD_SelfGlobalFlow.class, globalFunctionName = "work", transit = "afterStep")
  static void step() {}

  @TransitFunction
  static Transition afterStep(@Terminal Transition end) {
    return end;
  }
}

// ---------------- FlowDependencies fixtures (not valid Flows, only scanned) ----------------

class FD_Generic<T> {}

@FlowType(firstStep = "x")
class FD_Types {
  static <T> void types(
      List<? extends FD_Child> wildcard,
      Map<String, FD_Generic<FD_RepoFlow>> nested,
      FD_Globals[] array,
      List<? super FD_Profile> lower,
      T typeVariable,
      String notFlower) {}
}

@Retention(RetentionPolicy.RUNTIME)
@interface FD_Ref {
  Class<?> value();
}

@Retention(RetentionPolicy.RUNTIME)
@interface FD_Refs {
  FD_Ref[] value();
}

@FD_Refs({@FD_Ref(FD_Child.class), @FD_Ref(String.class)})
class FD_AnnotatedBase {}

@FlowType(firstStep = "x")
class FD_AnnotatedSub extends FD_AnnotatedBase {
  @FD_Ref(FD_RepoFlow.class)
  static void method() {}
}
