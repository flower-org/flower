package com.flower.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.event.DisableDefaultEventProfiles;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.flow.FlowType;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.EventExceptionHandler;
import com.flower.conf.FlowerConfiguration;
import com.flower.conf.FlowerEngine;
import com.flower.conf.PresetInjectedFields;
import com.flower.conf.Transition;
import com.flower.conf.UnattachedEventProfileStates;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

public class ConfigurationValidatorTest {
  static void withFlower(Consumer<FlowerEngine> test) {
    FlowerEngine flower = new Flower();
    try {
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void validatorsSeeTheEffectiveConfiguration() {
    withFlower(
        flower -> {
          flower.registerFlowWithDependencies(CV_ListingFlow.class, CV_IsolatedChildFlow.class);
          flower.registerEventProfile(CV_Default.class, true);
          AtomicReference<Map<Class<?>, Set<Class<?>>>> seen = new AtomicReference<>();
          flower.registerConfigurationValidator(
              configuration -> {
                Map<Class<?>, Set<Class<?>>> profiles = new HashMap<>();
                for (Class<?> flowType : configuration.getFlowTypes()) {
                  profiles.put(flowType, configuration.getEventProfiles(flowType));
                }
                seen.set(profiles);
              });
          flower.initialize();

          assertEquals(
              Map.of(
                  CV_ListingFlow.class, Set.of(CV_Listed.class, CV_Default.class),
                  CV_PlainFlow.class, Set.of(CV_Default.class),
                  CV_IsolatedChildFlow.class, Set.of()),
              seen.get());
        });
  }

  @Test
  void validatorsRunInRegistrationOrder() {
    withFlower(
        flower -> {
          List<String> calls = new ArrayList<>();
          flower.registerFlow(CV_PlainFlow.class);
          flower.registerConfigurationValidator(configuration -> calls.add("first"));
          flower.registerConfigurationValidator(configuration -> calls.add("second"));
          flower.initialize();

          assertEquals(List.of("first", "second"), calls);
          flower.getFlowExec(CV_PlainFlow.class);
        });
  }

  @Test
  void frozenRegistrationIsReportedBeforeArgumentErrors() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          flower.initialize();

          // Each argument is invalid too: generic, or not a DI profile
          for (Runnable registration :
              List.<Runnable>of(
                  () -> flower.registerEventProfile(CV_Generic.class),
                  () -> flower.registerEventProfile(CV_Generic.class, true),
                  () -> flower.registerGlobalFunctions(CV_Generic.class),
                  () -> flower.registerDependencyInjectionProfile(new Object()))) {
            IllegalStateException e = assertThrows(IllegalStateException.class, registration::run);
            assertTrue(e.getMessage().contains("before initialize()"), e.getMessage());
          }
        });
  }

  @Test
  void failingValidatorFailsInitializeAndKeepsTheEngineUnavailable() {
    withFlower(
        flower -> {
          RuntimeException failure = new IllegalStateException("rejected");
          List<String> calls = new ArrayList<>();
          flower.registerFlow(CV_PlainFlow.class);
          flower.registerConfigurationValidator(
              configuration -> {
                throw failure;
              });
          flower.registerConfigurationValidator(configuration -> calls.add("after the failing one"));

          assertSame(failure, assertThrows(IllegalStateException.class, flower::initialize));
          assertEquals(List.of(), calls);
          assertNotInitialized(flower);
        });
  }

  @Test
  void coreValidationFailureKeepsTheEngineUnavailableAndSkipsValidators() {
    withFlower(
        flower -> {
          List<String> calls = new ArrayList<>();
          flower.registerFlow(CV_CyclicFlow.class);
          flower.registerConfigurationValidator(configuration -> calls.add("validator"));

          assertThrows(RuntimeException.class, flower::initialize);
          assertEquals(List.of(), calls);
          assertNotInitialized(flower);
        });
  }

  @Test
  void validatorsCantBeRegisteredOnceInitializeIsCalled() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          AtomicReference<RuntimeException> fromValidator = new AtomicReference<>();
          flower.registerConfigurationValidator(
              configuration -> {
                try {
                  flower.registerConfigurationValidator(c -> {});
                } catch (RuntimeException e) {
                  fromValidator.set(e);
                }
              });
          flower.initialize();

          assertTrue(fromValidator.get() instanceof IllegalStateException, String.valueOf(fromValidator.get()));
          assertTrue(fromValidator.get().getMessage().contains("in progress"), fromValidator.get().getMessage());
          IllegalStateException e =
              assertThrows(IllegalStateException.class, () -> flower.registerConfigurationValidator(c -> {}));
          assertTrue(e.getMessage().contains("before initialize()"), e.getMessage());
          assertTrue(e.getMessage().contains("already initialized"), e.getMessage());
        });
  }

  @Test
  void reentrantInitializeFromAValidatorFailsAndKeepsTheEngineUnavailable() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          AtomicBoolean first = new AtomicBoolean(true);
          AtomicReference<RuntimeException> nested = new AtomicReference<>();
          flower.registerConfigurationValidator(
              configuration -> {
                if (first.getAndSet(false)) {
                  try {
                    flower.initialize();
                  } catch (RuntimeException e) {
                    nested.set(e);
                  }
                  throw new IllegalStateException("rejected");
                }
              });

          IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
          assertEquals("rejected", e.getMessage());
          assertTrue(nested.get() instanceof IllegalStateException, String.valueOf(nested.get()));
          assertNotInitialized(flower);
        });
  }

  @Test
  void initializeIsOneShot() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          AtomicBoolean reject = new AtomicBoolean(false);
          flower.registerConfigurationValidator(
              configuration -> {
                if (reject.get()) throw new IllegalStateException("rejected");
              });
          flower.initialize();

          reject.set(true);
          IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
          assertTrue(e.getMessage().contains("only once"), e.getMessage());
          // The first, successful initialization stands: the validator didn't run again
          flower.getFlowExec(CV_PlainFlow.class);
        });
  }

  @Test
  void failedEngineCantBeInitializedAgain() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          AtomicBoolean reject = new AtomicBoolean(true);
          flower.registerConfigurationValidator(
              configuration -> {
                if (reject.get()) throw new IllegalStateException("rejected");
              });
          assertThrows(IllegalStateException.class, flower::initialize);

          reject.set(false);
          IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
          assertTrue(e.getMessage().contains("has failed"), e.getMessage());
          assertNotInitialized(flower);
        });
  }

  @Test
  void structuralRegistrationIsFrozenDuringInitialize() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          List<String> accepted = new ArrayList<>();
          flower.registerConfigurationValidator(configuration -> accepted.addAll(tryAllRegistrations(flower)));
          flower.initialize();

          assertEquals(List.of(), accepted);
          assertEquals(Set.of(CV_PlainFlow.class), flower.getFlowTypes());
        });
  }

  @Test
  void structuralRegistrationIsFrozenAfterInitialize() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          flower.initialize();

          assertEquals(List.of(), tryAllRegistrations(flower));
          // Runtime policies aren't structural
          flower.setPresetInjectedFields(PresetInjectedFields.PREFER_INJECTED);
          flower.setUnattachedEventProfileStates(UnattachedEventProfileStates.WARN);
          flower.setEventExceptionHandler(EventExceptionHandler.LOGGING);
        });
  }

  @Test
  void structuralRegistrationIsFrozenAfterAFailedInitialize() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          flower.registerConfigurationValidator(
              configuration -> {
                throw new IllegalStateException("rejected");
              });
          assertThrows(IllegalStateException.class, flower::initialize);

          assertEquals(List.of(), tryAllRegistrations(flower));
        });
  }

  /** Tries every structural registration; returns those that weren't rejected with IllegalStateException. */
  static List<String> tryAllRegistrations(FlowerEngine flower) {
    Map<String, Runnable> registrations = new LinkedHashMap<>();
    registrations.put("registerFlow", () -> flower.registerFlow(CV_ListingFlow.class));
    registrations.put("registerFlowWithDependencies", () -> flower.registerFlowWithDependencies(CV_ListingFlow.class));
    registrations.put("registerGlobalFunctions", () -> flower.registerGlobalFunctions(CV_GlobalFunctions.class));
    registrations.put("registerEventProfile", () -> flower.registerEventProfile(CV_Listed.class));
    registrations.put("registerEventProfile(default)", () -> flower.registerEventProfile(CV_Default.class, true));
    registrations.put(
        "registerEventProfile(factory)", () -> flower.registerEventProfile(CV_Default.class, true, CV_Default::new));
    registrations.put(
        "registerDependencyInjectionProfile(type)",
        () -> flower.registerDependencyInjectionProfile(CV_Deps.class, new CV_Deps() {}, true));
    registrations.put(
        "registerDependencyInjectionProfile(instance)",
        () -> flower.registerDependencyInjectionProfile(new CV_Deps() {}, true));
    registrations.put("registerConfigurationValidator", () -> flower.registerConfigurationValidator(c -> {}));

    List<String> accepted = new ArrayList<>();
    registrations.forEach(
        (name, registration) -> {
          try {
            registration.run();
            accepted.add(name);
          } catch (IllegalStateException e) {
            if (!e.getMessage().contains("before initialize()")) accepted.add(name + ": " + e.getMessage());
          }
        });
    return accepted;
  }

  @Test
  void validatorsCantRunFlowsDuringValidation() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          AtomicReference<RuntimeException> fromValidator = new AtomicReference<>();
          flower.registerConfigurationValidator(
              configuration -> {
                try {
                  flower.getFlowExec(CV_PlainFlow.class);
                } catch (RuntimeException e) {
                  fromValidator.set(e);
                }
              });
          flower.initialize();

          assertTrue(fromValidator.get() instanceof IllegalStateException, String.valueOf(fromValidator.get()));
        });
  }

  @Test
  void configurationRejectsUnregisteredFlows() {
    withFlower(
        flower -> {
          flower.registerFlow(CV_PlainFlow.class);
          AtomicReference<FlowerConfiguration> configuration = new AtomicReference<>();
          flower.registerConfigurationValidator(configuration::set);
          flower.initialize();

          assertThrows(IllegalStateException.class, () -> configuration.get().getEventProfiles(CV_ListingFlow.class));
          assertThrows(
              UnsupportedOperationException.class, () -> configuration.get().getFlowTypes().add(CV_ListingFlow.class));
        });
  }

  @Test
  void rejectsNullValidator() {
    withFlower(flower -> assertThrows(NullPointerException.class, () -> flower.registerConfigurationValidator(null)));
  }

  static void assertNotInitialized(FlowerEngine flower) {
    assertThrows(IllegalStateException.class, () -> flower.getFlowExec(CV_PlainFlow.class));
    assertThrows(IllegalStateException.class, () -> flower.getFlowResumer(CV_PlainFlow.class));
    assertThrows(IllegalStateException.class, flower::getFlowTypes);
    assertThrows(IllegalStateException.class, () -> flower.getEventProfiles(CV_PlainFlow.class));
  }
}

@FlowType(firstStep = "first")
class CV_PlainFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "first")
@EventProfiles({CV_Listed.class})
class CV_ListingFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = CV_PlainFlow.class)
@DisableDefaultEventProfiles(all = true)
class CV_IsolatedChildFlow extends CV_PlainFlow {}

@FlowType(firstStep = "first", acyclic = true)
class CV_CyclicFlow {
  @SimpleStepFunction
  static Transition first(@StepRef Transition first) {
    return first;
  }
}

@EventProfileContainer(name = "CV_Listed")
class CV_Listed {
  public CV_Listed() {}
}

@EventProfileContainer(name = "CV_Default")
class CV_Default {
  public CV_Default() {}
}

class CV_GlobalFunctions {}

@DependencyInjectionProfile
interface CV_Deps {}

class CV_Generic<T> {}
