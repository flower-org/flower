package com.flower.di;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.anno.di.DisableDefaultDependencyInjection;
import com.flower.anno.di.Inject;
import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepCall;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.functions.TransitFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.events.InFromFlow;
import com.flower.anno.params.step.FlowFactory;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFactoryPrm;
import com.flower.conf.FlowResume;
import com.flower.conf.InOutPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.PresetInjectedFields;
import com.flower.conf.Transition;
import com.flower.di.other.DI_CrossPackageSub;
import com.flower.di.other.DI_RenameChild;
import com.flower.engine.Flower;
import java.io.Serializable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

public class DependencyInjectionTest {
  static <T> T run(Flower flower, Class<T> flowType, T flow) throws Exception {
    return flower.getFlowExec(flowType).runFlow(flow).getFuture().get(10, TimeUnit.SECONDS);
  }

  interface FlowerTest {
    void run(Flower flower) throws Exception;
  }

  /** Runs {@code test} with a new Flower, shut down afterwards. */
  static void withFlower(FlowerTest test) throws Exception {
    Flower flower = new Flower();
    try {
      test.run(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  static void assertFails(Executable executable, String expectedMessagePart) {
    IllegalStateException e = assertThrows(IllegalStateException.class, executable);
    assertTrue(e.getMessage().contains(expectedMessagePart), e.getMessage());
  }

  @SuppressWarnings("unchecked")
  static Throwable flowFailure(Flower flower, Class<?> flowType, Object flow) {
    Class<Object> type = (Class<Object>) flowType;
    ExecutionException e = assertThrows(ExecutionException.class, () -> run(flower, type, flow));
    return e.getCause();
  }

  // ---------------- Injection ----------------

  @Test
  void injectedField_readWithIn() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("real"));
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          DI_Flow flow = run(flower, DI_Flow.class, new DI_Flow());
          assertEquals("real", flow.result);
          assertEquals("real", flow.client.name);
        });
  }

  @Test
  void testsReplaceDependencyWithAnotherInstance() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("mock"));
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          assertEquals("mock", run(flower, DI_Flow.class, new DI_Flow()).result);
        });
  }

  @Test
  void singleArgumentRegistration_findsAnnotatedType() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(new DI_RealDeps("found"));
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          assertEquals("found", run(flower, DI_Flow.class, new DI_Flow()).result);
        });
  }

  @Test
  void getterCalledOncePerFieldPerFlow() throws Exception {
    withFlower(
        flower -> {
          DI_RealDeps deps = new DI_RealDeps("real");
          flower.registerDependencyInjectionProfile(DI_Deps.class, deps);
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          run(flower, DI_Flow.class, new DI_Flow());
          run(flower, DI_Flow.class, new DI_Flow());
          assertEquals(2, deps.calls.get());
        });
  }

  @Test
  void dependencyNames_derivedFromGetters() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_NamedDeps.class, new DI_NamedDeps());
          flower.registerFlow(DI_NamedFlow.class);
          flower.initialize();
          DI_NamedFlow flow = run(flower, DI_NamedFlow.class, new DI_NamedFlow());
          assertEquals(Boolean.TRUE, flow.enabled);
          assertEquals("kucoin", flow.kucoinClient.name);
          assertEquals("other", flow.renamed);
          assertEquals("url", flow.URL);
        });
  }

  @Test
  void stateNameDifferentFromJavaFieldName_injectedAndInitialized() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_NamedDeps.class, new DI_NamedDeps());
          flower.registerFlow(DI_RenamedFieldFlow.class);
          // The non-@Nullable @In reads kucoinClient, the @State name of Java field "client"
          flower.initialize();
          assertEquals("kucoin", run(flower, DI_RenamedFieldFlow.class, new DI_RenamedFieldFlow()).client.name);
        });
  }

  @Test
  void duplicateStateNameWithInjectedField_rejectedAtRegistration() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_DuplicateStateNameFlow.class), "Duplicate state field name");
        });
  }

  @Test
  void getterInheritedFromGenericSupertype_resolved() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_SubDeps.class, () -> new DI_Client("inherited"));
          flower.registerFlow(DI_SubDepsFlow.class);
          flower.initialize();
          assertEquals("inherited", run(flower, DI_SubDepsFlow.class, new DI_SubDepsFlow()).client.name);
        });
  }

  @Test
  void resumedFlow_reinjected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("resumed"));
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          DI_Flow flow =
              flower
                  .getFlowResumer(DI_Flow.class)
                  .resume(FlowResume.after(EventType.BEFORE_FLOW, new DI_Flow()).build())
                  .getFuture()
                  .get(10, TimeUnit.SECONDS);
          assertEquals("resumed", flow.result);
        });
  }

  // ---------------- Defaults ----------------

  @Test
  void defaultProfile_attachedWithoutInject() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("default"), true);
          flower.registerFlow(DI_DefaultFlow.class);
          flower.initialize();
          assertEquals("default", run(flower, DI_DefaultFlow.class, new DI_DefaultFlow()).client.name);
        });
  }

  @Test
  void defaultProfile_disabledAll_noProvider() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("default"), true);
          assertFails(() -> flower.registerFlow(DI_DisableAllFlow.class), "has no provider");
        });
  }

  @Test
  void defaultProfile_disabledByValue_noProvider() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("default"), true);
          assertFails(() -> flower.registerFlow(DI_DisableValueFlow.class), "has no provider");
        });
  }

  @Test
  void injectOfDefaultProfile_attachedOnce() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("default"), true);
          // DI_Flow also lists DI_Deps in @Inject: no collision with itself
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          assertEquals("default", run(flower, DI_Flow.class, new DI_Flow()).result);
        });
  }

  @Test
  void disableAllDefaults_includesDefaultsRegisteredLater() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("injected"));
          flower.registerFlow(DI_DisableAllInjectFlow.class);
          // Also provides client: would collide, but the Flow disables all defaults
          flower.registerDependencyInjectionProfile(DI_OtherDeps.class, () -> new DI_Client("default"), true);
          flower.initialize();
          assertEquals(
              "injected", run(flower, DI_DisableAllInjectFlow.class, new DI_DisableAllInjectFlow()).client.name);
        });
  }

  @Test
  void lateDefaultProfile_collidingWithRegisteredFlow_rejectedAndNotRegistered() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("real"));
          flower.registerFlow(DI_Flow.class);
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_OtherDeps.class, () -> new DI_Client("x"), true),
              "provided by several DI profiles");
          // Not registered: can be registered again, as a non-default
          flower.registerDependencyInjectionProfile(DI_OtherDeps.class, () -> new DI_Client("x"));
          flower.initialize();
          assertEquals("real", run(flower, DI_Flow.class, new DI_Flow()).result);
        });
  }

  // ---------------- Resolution errors (at registration) ----------------

  @Test
  void injectNotRegistered_rejected() throws Exception {
    withFlower(flower -> assertFails(() -> flower.registerFlow(DI_Flow.class), "isn't registered"));
  }

  @Test
  void noProvider_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_NamedDeps.class, new DI_NamedDeps());
          assertFails(() -> flower.registerFlow(DI_WrongInjectFlow.class), "INJECTED state field [client]");
        });
  }

  @Test
  void collision_rejectedOnlyForInjectedNames() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          flower.registerDependencyInjectionProfile(DI_OtherDeps.class, () -> new DI_Client("b"));
          assertFails(() -> flower.registerFlow(DI_CollidingFlow.class), "provided by several DI profiles");
          flower.registerFlow(DI_NonCollidingFlow.class);
        });
  }

  @Test
  void subclassOfParameterizedType_andWildcard_assignable() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_SubtypeDeps.class, new DI_SubtypeDepsImpl());
          flower.registerFlow(DI_SubtypeFlow.class);
          flower.initialize();
          DI_SubtypeFlow flow = run(flower, DI_SubtypeFlow.class, new DI_SubtypeFlow());
          assertEquals("price", flow.prices.get());
          assertSame(DI_Client.class, flow.clientClass);
        });
  }

  @Test
  void primitiveGetters_injectedIntoBoxedFields() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_PrimitiveDeps.class, new DI_PrimitiveDeps());
          flower.registerFlow(DI_BoxedFlow.class);
          flower.initialize();
          DI_BoxedFlow flow = run(flower, DI_BoxedFlow.class, new DI_BoxedFlow());
          assertEquals(Boolean.TRUE, flow.enabled);
          assertEquals(3, flow.maxRetries);
          assertEquals(7, flow.number);
          assertEquals(7, flow.serializable);
          assertEquals(7, flow.object);
        });
  }

  @Test
  void typeMismatch_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_WrongTypeFlow.class), "not assignable from");
        });
  }

  @Test
  void injectListsNonProfile_rejected() throws Exception {
    withFlower(
        flower ->
            assertFails(
                () -> flower.registerFlow(DI_InjectNonProfileFlow.class), "isn't a @DependencyInjectionProfile"));
  }

  @Test
  void listedAndDisabled_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_ListedAndDisabledFlow.class), "both in @Inject");
        });
  }

  @Test
  void disableNeitherValueNorAll_rejected() throws Exception {
    withFlower(
        flower -> assertFails(() -> flower.registerFlow(DI_DisableNothingFlow.class), "either value or all"));
  }

  @Test
  void abstractFlowWithInject_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_AbstractInjectFlow.class), "Abstract FlowType can't have @Inject");
        });
  }

  @Test
  void invalidInjectedFields_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_FinalFieldFlow.class), "can't be final");
          assertFails(() -> flower.registerFlow(DI_StaticFieldFlow.class), "can't be static");
          assertFails(() -> flower.registerFlow(DI_PrimitiveFieldFlow.class), "can't be primitive");
          assertFails(
              () -> flower.registerFlow(DI_NullableFieldFlow.class),
              "can't be both @Nullable and @State(init = INJECTED)");
        });
  }

  @Test
  void registrationAfterInitialize_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.initialize();
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("late")),
              "Register DI profiles before initialize()");
        });
  }

  @Test
  void abstractFlow_invalidInjectedField_rejectedAtRegistration() throws Exception {
    withFlower(flower -> assertFails(() -> flower.registerFlow(DI_AbstractFinalField.class), "can't be final"));
  }

  @Test
  void registerFlowWithDependencies_withInject() throws Exception {
    withFlower(
        flower -> {
          DI_ClientProfile.seen.set(null);
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("discovered"));
          // Discovers DI_ClientProfile (from @EventProfiles), which has its own @Inject
          flower.registerFlowWithDependencies(DI_Flow.class, DI_ProfiledFlow.class);
          flower.initialize();
          assertEquals("discovered", run(flower, DI_Flow.class, new DI_Flow()).result);
          run(flower, DI_ProfiledFlow.class, new DI_ProfiledFlow());
          assertEquals("discovered", DI_ClientProfile.seen.get());
        });
  }

  @Test
  void registerFlowWithDependencies_doesNotRegisterDiProfilesAsOtherFlowerTypes() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_DualProfile.class, new DI_DualProfile());
          flower.registerFlowWithDependencies(DI_DualInjectFlow.class, DI_DualDisableFlow.class);
          // Would be a duplicate if @Inject or @DisableDefaultDependencyInjection had registered it as an EventProfile
          flower.registerEventProfile(DI_DualProfile.class);
        });
  }

  @Test
  void mermaidGraph_needsNoDiProfiles() {
    String diagram = Flower.buildMermaidGraph(DI_Flow.class);
    assertTrue(diagram.contains("step"), diagram);
    // Its EventProfile has INJECTED fields too
    assertTrue(Flower.buildMermaidGraph(DI_ProfiledFlow.class).contains("step"));
  }

  // ---------------- Inheritance and generics ----------------

  @Test
  void childFlow_inheritsInjectedFieldOfGenericParent() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("child"));
          flower.registerFlow(DI_GenericBase.class, DI_ConcreteChild.class);
          flower.initialize();
          assertEquals("child", run(flower, DI_ConcreteChild.class, new DI_ConcreteChild()).result);
        });
  }

  @Test
  void genericChildFlow_ofFixedParent_resolved() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("generic child"));
          flower.registerFlow(DI_GenericBase.class, DI_GenericChildOfFixedBase.class);
          flower.initialize();
          assertEquals(
              "generic child",
              run(flower, DI_GenericChildOfFixedBase.class, new DI_GenericChildOfFixedBase<>()).result);
        });
  }

  @Test
  void genericChildFlow_forwardingTypeVariable_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_ForwardingChild.class), "type variables");
        });
  }

  @Test
  void childFlow_notRepeatingInject_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("child"));
          flower.registerFlow(DI_GenericBase.class);
          assertFails(() -> flower.registerFlow(DI_ForgetfulChild.class), "has no provider");
        });
  }

  @Test
  void childFlow_resolvedFieldTypeMismatch_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("child"));
          assertFails(() -> flower.registerFlow(DI_WrongChild.class), "not assignable from");
        });
  }

  @Test
  void concreteGenericFlow_unresolvedTypeVariable_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(() -> flower.registerFlow(DI_GenericFlow.class), "type variables");
        });
  }

  // ---------------- Read-only ----------------

  @Test
  void outToInjectedField_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          flower.registerFlow(DI_OutFlow.class);
          assertFails(flower::initialize, "can't refer to @State(init = INJECTED) field");
        });
  }

  @Test
  void inOutAndReturnToInjectedField_rejected() throws Exception {
    for (Class<?> flowType : new Class<?>[] {DI_InOutFlow.class, DI_ReturnToFlow.class}) {
      withFlower(
          flower -> {
            flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
            flower.registerFlow(flowType);
            assertFails(flower::initialize, "can't refer to @State(init = INJECTED) field");
          });
    }
  }

  @Test
  void outThroughGlobalFunctionCallToInjectedField_rejected() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          flower.registerGlobalFunctions(DI_Globals.class);
          flower.registerFlow(DI_GlobalOutFlow.class);
          assertFails(flower::initialize, "can't refer to @State(init = INJECTED) field");
        });
  }

  @Test
  void childFlowFromFlowFactory_injectedWithItsOwnProfiles() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("child client"));
          flower.registerFlowWithDependencies(DI_ParentFlow.class);
          flower.initialize();
          // The parent has no @Inject; the child, DI_Flow, gets its own
          assertEquals("child client", run(flower, DI_ParentFlow.class, new DI_ParentFlow()).childResult);
        });
  }

  @Test
  void eventProfileOutAndInOutToItsInjectedField_rejected() throws Exception {
    for (Class<?> profileType : new Class<?>[] {DI_OutProfile.class, DI_InOutProfile.class}) {
      withFlower(
          flower -> {
            flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
            flower.registerEventProfile(profileType, true);
            flower.registerFlow(DI_PlainFlow.class);
            assertFails(flower::initialize, "can't refer to @State(init = INJECTED) field");
          });
    }
  }

  // ---------------- Preset fields and failures (at Flow creation) ----------------

  @Test
  void presetField_failByDefault() throws Exception {
    withFlower(
        flower -> {
          DI_RealDeps deps = new DI_RealDeps("injected");
          flower.registerDependencyInjectionProfile(DI_Deps.class, deps);
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          assertEquals(PresetInjectedFields.FAIL, flower.getPresetInjectedFields());
          Throwable failure = flowFailure(flower, DI_Flow.class, new DI_Flow(new DI_Client("preset")));
          assertTrue(failure.getMessage().contains("it's already set"), failure.getMessage());
          assertEquals(0, deps.calls.get());
        });
  }

  @Test
  void presetField_preferPreset_keptAndGetterNotCalled() throws Exception {
    withFlower(
        flower -> {
          DI_RealDeps deps = new DI_RealDeps("injected");
          flower.registerDependencyInjectionProfile(DI_Deps.class, deps);
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          flower.setPresetInjectedFields(PresetInjectedFields.PREFER_PRESET);
          assertEquals("preset", run(flower, DI_Flow.class, new DI_Flow(new DI_Client("preset"))).result);
          assertEquals(0, deps.calls.get());
        });
  }

  @Test
  void presetField_preferInjected_overwritten() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("injected"));
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          flower.setPresetInjectedFields(PresetInjectedFields.PREFER_INJECTED);
          assertEquals("injected", run(flower, DI_Flow.class, new DI_Flow(new DI_Client("preset"))).result);
        });
  }

  @Test
  void getterThrows_flowFails() throws Exception {
    withFlower(
        flower -> {
          RuntimeException cause = new RuntimeException("boom");
          flower.registerDependencyInjectionProfile(
              DI_Deps.class,
              () -> {
                throw cause;
              });
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          Throwable failure = flowFailure(flower, DI_Flow.class, new DI_Flow());
          assertTrue(failure.getMessage().contains("failed, injecting state field [client]"), failure.getMessage());
          assertSame(cause, failure.getCause());
        });
  }

  @Test
  void getterReturnsNull_flowFails() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, () -> null);
          flower.registerFlow(DI_Flow.class);
          flower.initialize();
          Throwable failure = flowFailure(flower, DI_Flow.class, new DI_Flow());
          assertTrue(failure.getMessage().contains("returned null"), failure.getMessage());
        });
  }

  // ---------------- EventProfiles ----------------

  @Test
  void eventProfile_injectedFromItsOwnInject() throws Exception {
    withFlower(
        flower -> {
          DI_ClientProfile.seen.set(null);
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("profile"));
          flower.registerEventProfile(DI_ClientProfile.class);
          flower.registerFlow(DI_ProfiledFlow.class);
          flower.initialize();
          run(flower, DI_ProfiledFlow.class, new DI_ProfiledFlow());
          assertEquals("profile", DI_ClientProfile.seen.get());
        });
  }

  @Test
  void eventProfile_readsFlowsInjectedFieldWithInFromFlow() throws Exception {
    withFlower(
        flower -> {
          DI_FlowClientProfile.seen.set(null);
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("flow"));
          flower.registerEventProfile(DI_FlowClientProfile.class);
          flower.registerFlow(DI_FlowWithProfile.class);
          flower.initialize();
          run(flower, DI_FlowWithProfile.class, new DI_FlowWithProfile());
          assertEquals("flow", DI_FlowClientProfile.seen.get());
        });
  }

  @Test
  void eventProfile_doesNotSeeFlowsProfiles() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(
              () -> flower.registerEventProfile(DI_BareProfile.class),
              "EventProfiles don't get the DI profiles of their Flows: declare @Inject on the EventProfile");
        });
  }

  @Test
  void eventProfile_stateFactoryPreset_handledByPolicy() throws Exception {
    withFlower(
        flower -> {
          DI_ClientProfile.seen.set(null);
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("injected"));
          flower.registerEventProfile(
              DI_ClientProfile.class, false, () -> new DI_ClientProfile(new DI_Client("factory")));
          flower.registerFlow(DI_ProfiledFlow.class);
          flower.initialize();
          Throwable failure = flowFailure(flower, DI_ProfiledFlow.class, new DI_ProfiledFlow());
          assertTrue(failure.getMessage().contains("EventProfile [DI_ClientProfile]"), failure.getMessage());

          flower.setPresetInjectedFields(PresetInjectedFields.PREFER_PRESET);
          run(flower, DI_ProfiledFlow.class, new DI_ProfiledFlow());
          assertEquals("factory", DI_ClientProfile.seen.get());
        });
  }

  // ---------------- Provider discovery follows Java's override rules ----------------

  /** Registers {@code type} as a default DI profile, and returns the client DI_DefaultFlow gets from it. */
  static <P> String injectedClient(Class<P> type, P instance) throws Exception {
    AtomicReference<String> name = new AtomicReference<>();
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(type, instance, true);
          flower.registerFlow(DI_DefaultFlow.class);
          flower.initialize();
          name.set(run(flower, DI_DefaultFlow.class, new DI_DefaultFlow()).client.name);
        });
    return name.get();
  }

  @Test
  void siblingInterfaces_conflictingNamesForSameGetter_rejected() throws Exception {
    withFlower(
        flower ->
            assertFails(
                () -> flower.registerDependencyInjectionProfile(DI_ConflictingNames.class, () -> "x"),
                "conflicting @DependencyInjectionState names [foo, bar]"));
  }

  @Test
  void siblingInterfaces_narrowestReturnType_whateverTheExtendsOrder() throws Exception {
    assertEquals("wide first", injectedClient(DI_WideFirst.class, new DI_WideFirstImpl()));
    assertEquals("narrow first", injectedClient(DI_NarrowFirst.class, new DI_NarrowFirstImpl()));
  }

  @Test
  void deeperOverride_winsOverShallowerSupertype() throws Exception {
    assertEquals("diamond", injectedClient(DI_DiamondProfile.class, () -> new DI_Client("diamond")));
  }

  @Test
  void unannotatedCovariantOverride_narrowsType() throws Exception {
    assertEquals("covariant", injectedClient(DI_CovariantProfile.class, () -> new DI_Client("covariant")));
  }

  @Test
  void annotatedOverride_renames() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_RenamingProfile.class, () -> new DI_Client("x"), true);
          assertFails(() -> flower.registerFlow(DI_DefaultFlow.class), "has no provider");
        });
  }

  @Test
  void nullableOverrideOrImplementation_rejected() throws Exception {
    withFlower(
        flower -> {
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_NullableOverride.class, () -> new DI_Client("x")),
              "can't be @Nullable, including in overrides and implementations");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_NullableImpl()),
              "can't be @Nullable, including in overrides and implementations");
        });
  }

  @Test
  void packagePrivateMethods_overrideOnlyInTheirPackage() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_CrossPackageSub.class, new DI_CrossPackageSub());
          flower.registerFlow(DI_CrossPackageFlow.class);
          flower.initialize();
          DI_CrossPackageFlow flow = run(flower, DI_CrossPackageFlow.class, new DI_CrossPackageFlow());
          assertEquals("base helper", flow.helper.name);
          assertEquals("sub value", flow.value);
        });
  }

  @Test
  void renameThroughUnannotatedIntermediateOverride() throws Exception {
    withFlower(
        flower -> {
          flower.registerDependencyInjectionProfile(DI_RenameChild.class, new DI_RenameChild());
          flower.registerFlow(DI_RenamedFlow.class);
          flower.initialize();
          assertEquals("child", run(flower, DI_RenamedFlow.class, new DI_RenamedFlow()).newName);
        });
  }

  @Test
  void inheritedClassImplementation_overridesInterfaceDeclaration() throws Exception {
    withFlower(
        flower -> {
          // DI_Implementation.value() overrides DI_Contract.value() from DI_ContextProfile, so its name wins
          flower.registerDependencyInjectionProfile(DI_ContextProfile.class, new DI_ContextProfile());
          flower.registerFlow(DI_ContextFlow.class);
          flower.initialize();
          assertEquals("impl", run(flower, DI_ContextFlow.class, new DI_ContextFlow()).implName);
        });
  }

  @Test
  void privateGetter_rejected() throws Exception {
    withFlower(
        flower ->
            assertFails(
                () -> flower.registerDependencyInjectionProfile(DI_PrivateGetter.class, new DI_PrivateGetter()),
                "can't be private"));
  }

  // ---------------- DI profile errors ----------------

  @Test
  void invalidProfiles_rejected() throws Exception {
    withFlower(
        flower -> {
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_NotAProfile.class, new DI_NotAProfile()),
              "must be annotated with @DependencyInjectionProfile");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_GetterWithParameter.class, x -> "x"),
              "can't have parameters");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_VoidGetter.class, () -> {}),
              "must return a value");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_NullableGetter.class, () -> "x"),
              "can't be @Nullable");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_DuplicateNames.class, new DI_DuplicateNames()),
              "provides [client] twice");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_GenericProfile.class, new DI_GenericProfile<>()),
              "can't be generic");
          flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("a"));
          assertFails(
              () -> flower.registerDependencyInjectionProfile(DI_Deps.class, new DI_RealDeps("b")),
              "Duplicate DI profile type");
        });
  }

  @Test
  void singleArgumentRegistration_ambiguousOrMissing_rejected() throws Exception {
    withFlower(
        flower -> {
          assertFails(
              () -> flower.registerDependencyInjectionProfile(new DI_TwoProfiles()),
              "exactly one @DependencyInjectionProfile");
          assertFails(
              () -> flower.registerDependencyInjectionProfile(new Object()), "exactly one @DependencyInjectionProfile");
        });
  }
}

// ---------------- Dependencies and DI profiles ----------------

class DI_Client {
  final String name;

  DI_Client(String name) {
    this.name = name;
  }

  @Override
  public String toString() {
    return name;
  }
}

@DependencyInjectionProfile
interface DI_Deps {
  @DependencyInjectionState
  DI_Client getClient();
}

class DI_RealDeps implements DI_Deps {
  final DI_Client client;
  final AtomicInteger calls = new AtomicInteger();

  DI_RealDeps(String name) {
    client = new DI_Client(name);
  }

  @Override
  public DI_Client getClient() {
    calls.incrementAndGet();
    return client;
  }
}

/** Also provides [client]. */
@DependencyInjectionProfile
interface DI_OtherDeps {
  @DependencyInjectionState
  DI_Client client();
}

@DependencyInjectionProfile
class DI_NamedDeps {
  @DependencyInjectionState
  Boolean isEnabled() {
    return true;
  }

  @DependencyInjectionState
  DI_Client kucoinClient() {
    return new DI_Client("kucoin");
  }

  @DependencyInjectionState(name = "renamed")
  String getOther() {
    return "other";
  }

  @DependencyInjectionState
  String getURL() {
    return "url";
  }
}

interface DI_GenericSupplier<C> {
  @DependencyInjectionState
  C getClient();
}

@DependencyInjectionProfile
interface DI_SubDeps extends DI_GenericSupplier<DI_Client> {}

class DI_NotAProfile {}

@DependencyInjectionProfile
interface DI_GetterWithParameter {
  @DependencyInjectionState
  String get(String key);
}

@DependencyInjectionProfile
interface DI_VoidGetter {
  @DependencyInjectionState
  void run();
}

@DependencyInjectionProfile
interface DI_NullableGetter {
  @DependencyInjectionState
  @Nullable
  String getValue();
}

@DependencyInjectionProfile
class DI_DuplicateNames {
  @DependencyInjectionState
  DI_Client getClient() {
    return new DI_Client("a");
  }

  @DependencyInjectionState(name = "client")
  DI_Client other() {
    return new DI_Client("b");
  }
}

@DependencyInjectionProfile
class DI_GenericProfile<C> {}

@DependencyInjectionProfile
interface DI_ProfileA {}

@DependencyInjectionProfile
interface DI_ProfileB {}

class DI_TwoProfiles implements DI_ProfileA, DI_ProfileB {}

@DependencyInjectionProfile
class DI_PrimitiveDeps {
  @DependencyInjectionState
  boolean isEnabled() {
    return true;
  }

  @DependencyInjectionState
  int getMaxRetries() {
    return 3;
  }

  /** Boxed, then widened to the fields' supertypes of Integer. */
  @DependencyInjectionState
  int getNumber() {
    return 7;
  }

  @DependencyInjectionState
  int getSerializable() {
    return 7;
  }

  @DependencyInjectionState
  int getObject() {
    return 7;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_PrimitiveDeps.class)
class DI_BoxedFlow {
  @State(init = Init.INJECTED) Boolean enabled;
  @State(init = Init.INJECTED) Integer maxRetries;
  @State(init = Init.INJECTED) Number number;
  @State(init = Init.INJECTED) Serializable serializable;
  @State(init = Init.INJECTED) Object object;

  @SimpleStepFunction
  static Transition step(@In Integer maxRetries, @Terminal Transition end) {
    return end;
  }
}

class DI_Prices implements Supplier<String> {
  @Override
  public String get() {
    return "price";
  }
}

@DependencyInjectionProfile
interface DI_SubtypeDeps {
  @DependencyInjectionState
  DI_Prices getPrices();

  @DependencyInjectionState
  Class<DI_Client> getClientClass();
}

class DI_SubtypeDepsImpl implements DI_SubtypeDeps {
  @Override
  public DI_Prices getPrices() {
    return new DI_Prices();
  }

  @Override
  public Class<DI_Client> getClientClass() {
    return DI_Client.class;
  }
}

interface DI_LeftFoo {
  @DependencyInjectionState(name = "foo")
  String val();
}

interface DI_RightBar {
  @DependencyInjectionState(name = "bar")
  String val();
}

@DependencyInjectionProfile
interface DI_ConflictingNames extends DI_LeftFoo, DI_RightBar {}

interface DI_WideGetter {
  @DependencyInjectionState
  Object getClient();
}

interface DI_NarrowGetter {
  @DependencyInjectionState
  DI_Client getClient();
}

@DependencyInjectionProfile
interface DI_WideFirst extends DI_WideGetter, DI_NarrowGetter {}

class DI_WideFirstImpl implements DI_WideFirst {
  @Override
  public DI_Client getClient() {
    return new DI_Client("wide first");
  }
}

@DependencyInjectionProfile
interface DI_NarrowFirst extends DI_NarrowGetter, DI_WideGetter {}

class DI_NarrowFirstImpl implements DI_NarrowFirst {
  @Override
  public DI_Client getClient() {
    return new DI_Client("narrow first");
  }
}

/** Overrides DI_WideGetter.getClient() without repeating the annotation. */
interface DI_NarrowingOverride extends DI_WideGetter {
  @Override
  DI_Client getClient();
}

interface DI_Middle extends DI_NarrowingOverride {}

/** DI_WideGetter is a direct supertype, closer in BFS than DI_NarrowingOverride, which overrides it. */
@DependencyInjectionProfile
interface DI_DiamondProfile extends DI_WideGetter, DI_Middle {}

@DependencyInjectionProfile
interface DI_CovariantProfile extends DI_WideGetter {
  @Override
  DI_Client getClient();
}

@DependencyInjectionProfile
interface DI_RenamingProfile extends DI_WideGetter {
  @Override
  @DependencyInjectionState(name = "renamedClient")
  DI_Client getClient();
}

@DependencyInjectionProfile
interface DI_NullableOverride extends DI_WideGetter {
  @Override
  @Nullable
  DI_Client getClient();
}

class DI_NullableImpl implements DI_Deps {
  @Override
  @Nullable
  public DI_Client getClient() {
    return null;
  }
}

@DependencyInjectionProfile
class DI_PrivateGetter {
  @DependencyInjectionState
  private DI_Client getClient() {
    return new DI_Client("private");
  }
}

// ---------------- Flows ----------------

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_Flow {
  @State(init = Init.INJECTED) DI_Client client;
  @State String result;

  DI_Flow() {}

  DI_Flow(DI_Client client) {
    this.client = client;
  }

  @SimpleStepFunction
  static Transition step(@In DI_Client client, @Out OutPrm<String> result, @Terminal Transition end) {
    result.setOutValue(client.name);
    return end;
  }
}

/** Doesn't implement DI_Contract: its value() overrides DI_Contract.value() only from DI_ContextProfile. */
class DI_Implementation {
  @DependencyInjectionState(name = "implName")
  public String value() {
    return "impl";
  }
}

interface DI_Contract {
  @DependencyInjectionState(name = "contractName")
  String value();
}

@DependencyInjectionProfile
class DI_ContextProfile extends DI_Implementation implements DI_Contract {}

@FlowType(firstStep = "step")
@Inject(DI_ContextProfile.class)
class DI_ContextFlow {
  @State(init = Init.INJECTED) String implName;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_RenameChild.class)
class DI_RenamedFlow {
  @State(init = Init.INJECTED) String newName;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_CrossPackageSub.class)
class DI_CrossPackageFlow {
  @State(init = Init.INJECTED) DI_Client helper;
  @State(init = Init.INJECTED) String value;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_SubtypeDeps.class)
class DI_SubtypeFlow {
  @State(init = Init.INJECTED) Supplier<String> prices;
  @State(init = Init.INJECTED) Class<?> clientClass;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_NamedDeps.class)
class DI_NamedFlow {
  @State(init = Init.INJECTED) Boolean enabled;
  @State(init = Init.INJECTED) DI_Client kucoinClient;
  @State(init = Init.INJECTED) String renamed;
  @State(init = Init.INJECTED) String URL;

  @SimpleStepFunction
  static Transition step(@In Boolean enabled, @In String renamed, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_NamedDeps.class)
class DI_RenamedFieldFlow {
  @State(name = "kucoinClient", init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@In DI_Client kucoinClient, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_DuplicateStateNameFlow {
  @State(name = "client", init = Init.INJECTED) DI_Client injected;
  @State(name = "client") DI_Client other;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_SubDeps.class)
class DI_SubDepsFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@In DI_Client client, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
class DI_DefaultFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@In DI_Client client, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@DisableDefaultDependencyInjection(all = true)
class DI_DisableAllFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
@DisableDefaultDependencyInjection(all = true)
class DI_DisableAllInjectFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@DisableDefaultDependencyInjection(DI_Deps.class)
class DI_DisableValueFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_NamedDeps.class)
class DI_WrongInjectFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject({DI_Deps.class, DI_OtherDeps.class})
class DI_CollidingFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

/** Attaches both profiles providing [client], but doesn't inject it. */
@FlowType(firstStep = "step")
@Inject({DI_Deps.class, DI_OtherDeps.class})
class DI_NonCollidingFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_WrongTypeFlow {
  @State(init = Init.INJECTED) String client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_NotAProfile.class)
class DI_InjectNonProfileFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
@DisableDefaultDependencyInjection(DI_Deps.class)
class DI_ListedAndDisabledFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@DisableDefaultDependencyInjection
class DI_DisableNothingFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
abstract class DI_AbstractInjectFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_FinalFieldFlow {
  @State(init = Init.INJECTED) final DI_Client client = new DI_Client("final");

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

/** Both a DI profile and an EventProfile. */
@DependencyInjectionProfile
@EventProfileContainer(name = "DI_DualProfile")
class DI_DualProfile {
  public DI_DualProfile() {}
}

@FlowType(firstStep = "step")
@Inject(DI_DualProfile.class)
class DI_DualInjectFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@DisableDefaultDependencyInjection(DI_DualProfile.class)
class DI_DualDisableFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
abstract class DI_AbstractFinalField {
  @State(init = Init.INJECTED) final DI_Client client = new DI_Client("final");

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_StaticFieldFlow {
  @State(init = Init.INJECTED) static DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_PrimitiveFieldFlow {
  @State(init = Init.INJECTED) int client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_NullableFieldFlow {
  @Nullable @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
abstract class DI_GenericBase<C> {
  @State(init = Init.INJECTED) C client;
  @State String result;

  @SimpleStepFunction
  static <C> Transition step(@In C client, @Out OutPrm<String> result, @Terminal Transition end) {
    result.setOutValue(String.valueOf(client));
    return end;
  }
}

@FlowType(extendz = DI_GenericBase.class)
@Inject(DI_Deps.class)
class DI_ConcreteChild extends DI_GenericBase<DI_Client> {}

@FlowType(extendz = DI_GenericBase.class)
class DI_ForgetfulChild extends DI_GenericBase<DI_Client> {}

@FlowType(extendz = DI_GenericBase.class)
@Inject(DI_Deps.class)
class DI_GenericChildOfFixedBase<X> extends DI_GenericBase<DI_Client> {}

@FlowType(extendz = DI_GenericBase.class)
@Inject(DI_Deps.class)
class DI_ForwardingChild<X> extends DI_GenericBase<X> {}

@FlowType(extendz = DI_GenericBase.class)
@Inject(DI_Deps.class)
class DI_WrongChild extends DI_GenericBase<Integer> {}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_GenericFlow<C> {
  @State(init = Init.INJECTED) C client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_InOutFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@InOut InOutPrm<DI_Client> client, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_ReturnToFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @StepFunction(returnTo = "client", transit = "transit")
  static DI_Client step() {
    return new DI_Client("returned");
  }

  @TransitFunction
  static Transition transit(@Terminal Transition end) {
    return end;
  }
}

@GlobalFunctionContainer
class DI_Globals {
  @GlobalFunction
  static Transition replace(@Out OutPrm<DI_Client> client, @Terminal Transition end) {
    client.setOutValue(new DI_Client("replaced"));
    return end;
  }
}

/** Writes its INJECTED field through a Global Function call. */
@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_GlobalOutFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepCall(globalFunctionContainer = DI_Globals.class, globalFunctionName = "replace")
  static Transition step(@Out OutPrm<DI_Client> client, @Terminal Transition end) {
    return null;
  }
}

/** Runs DI_Flow as a child Flow; has no DI itself. */
@FlowType(firstStep = "runChild")
class DI_ParentFlow {
  @State @Nullable String childResult;

  @SimpleStepFunction
  static CompletableFuture<Transition> runChild(
      @FlowFactory FlowFactoryPrm<DI_Flow> childFlowFactory,
      @Out OutPrm<String> childResult,
      @Terminal Transition end) {
    return childFlowFactory
        .runChildFlow(new DI_Flow())
        .getFuture()
        .thenApply(
            child -> {
              childResult.setOutValue(child.result);
              return end;
            });
  }
}

@FlowType(firstStep = "step")
class DI_PlainFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "DI_OutProfile")
@Inject(DI_Deps.class)
class DI_OutProfile {
  @State(init = Init.INJECTED) DI_Client client;

  public DI_OutProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.SYNCHRONIZED)
  static void replace(@Out OutPrm<DI_Client> client) {
    client.setOutValue(new DI_Client("out"));
  }
}

@EventProfileContainer(name = "DI_InOutProfile")
@Inject(DI_Deps.class)
class DI_InOutProfile {
  @State(init = Init.INJECTED) DI_Client client;

  public DI_InOutProfile() {}

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.SYNCHRONIZED)
  static void replace(@InOut InOutPrm<DI_Client> client) {}
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
class DI_OutFlow {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Out OutPrm<DI_Client> client, @Terminal Transition end) {
    client.setOutValue(new DI_Client("out"));
    return end;
  }
}

// ---------------- EventProfiles ----------------

@EventProfileContainer(name = "DI_ClientProfile")
@Inject(DI_Deps.class)
class DI_ClientProfile {
  static final AtomicReference<String> seen = new AtomicReference<>();

  @State(init = Init.INJECTED) DI_Client client;

  public DI_ClientProfile() {}

  DI_ClientProfile(DI_Client client) {
    this.client = client;
  }

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.SYNCHRONIZED)
  static void report(@In DI_Client client) {
    seen.set(client.name);
  }
}

@FlowType(firstStep = "step")
@EventProfiles({DI_ClientProfile.class})
class DI_ProfiledFlow {
  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "DI_FlowClientProfile")
class DI_FlowClientProfile {
  static final AtomicReference<String> seen = new AtomicReference<>();

  public DI_FlowClientProfile() {}

  @EventFunction(types = EventType.AFTER_FLOW, concurrency = Concurrency.SYNCHRONIZED)
  static void report(@InFromFlow @Nullable DI_Client client) {
    seen.set(client == null ? null : client.name);
  }
}

@FlowType(firstStep = "step")
@Inject(DI_Deps.class)
@EventProfiles({DI_FlowClientProfile.class})
class DI_FlowWithProfile {
  @State(init = Init.INJECTED) DI_Client client;

  @SimpleStepFunction
  static Transition step(@Terminal Transition end) {
    return end;
  }
}

/** Has an INJECTED field but no @Inject: doesn't get the Flow's DI profiles. */
@EventProfileContainer(name = "DI_BareProfile")
class DI_BareProfile {
  @State(init = Init.INJECTED) DI_Client client;

  public DI_BareProfile() {}
}
