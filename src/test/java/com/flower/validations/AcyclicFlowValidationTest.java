package com.flower.validations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import com.flower.anno.flow.State;
import com.flower.anno.functions.GlobalFunction;
import com.flower.anno.functions.SimpleStepCall;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.functions.StepFunction;
import com.flower.anno.functions.TransitFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.step.FlowFactory;
import com.flower.anno.params.step.FlowRepo;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowExec;
import com.flower.conf.FlowFactoryPrm;
import com.flower.conf.FlowRepoPrm;
import com.flower.conf.InOutPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.flower.utilities.FuturesTool;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

public class AcyclicFlowValidationTest {

  private static IllegalStateException assertInitFails(
      Class<?>[] globalContainers, Class<?>... flows) {
    Flower flower = new Flower();
    try {
      for (Class<?> gc : globalContainers) {
        flower.registerGlobalFunctions(gc);
      }
      for (Class<?> flow : flows) {
        flower.registerFlow(flow);
      }
      return assertThrows(IllegalStateException.class, flower::initialize);
    } finally {
      flower.shutdownScheduler();
    }
  }

  private static IllegalStateException assertInitFails(Class<?>... flows) {
    return assertInitFails(new Class<?>[0], flows);
  }

  @Test
  void linearAndDiamondStepDagIsValidAndExecutes() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(DiamondAcyclicFlow.class);
      flower.initialize();

      FlowExec<DiamondAcyclicFlow> exec = flower.getFlowExec(DiamondAcyclicFlow.class);

      DiamondAcyclicFlow leftRun = new DiamondAcyclicFlow(true);
      exec.runFlow(leftRun).getFuture().get(5, TimeUnit.SECONDS);
      assertEquals("start->left->merge->done", leftRun.trace);

      DiamondAcyclicFlow rightRun = new DiamondAcyclicFlow(false);
      exec.runFlow(rightRun).getFuture().get(5, TimeUnit.SECONDS);
      assertEquals("start->right->merge->done", rightRun.trace);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void unannotatedCyclicAndRecursiveFlowsRemainAllowed() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(UnannotatedSelfLoopFlow.class);
      flower.registerFlow(UnannotatedRecursiveFlow.class);
      flower.registerFlow(DiamondAcyclicFlow.class);
      flower.initialize();
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void directStepSelfLoopRejected() {
    IllegalStateException e = assertInitFails(SelfLoopAcyclicFlow.class);
    assertTrue(e.getMessage().contains("SelfLoopAcyclicFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("step1 -> step1"), e.getMessage());
  }

  @Test
  void multiStepCycleAfterPrefixRejected() {
    IllegalStateException e = assertInitFails(MultiStepCycleAcyclicFlow.class);
    assertTrue(e.getMessage().contains("MultiStepCycleAcyclicFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("entry -> stepA -> stepB -> stepC -> stepA"), e.getMessage());
  }

  @Test
  void globalStepCallCycleRejected() {
    IllegalStateException e =
        assertInitFails(new Class<?>[] {AcyclicTestGlobals.class}, GlobalCallStepCycleFlow.class);
    assertTrue(e.getMessage().contains("GlobalCallStepCycleFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("first -> second -> first"), e.getMessage());
  }

  @Test
  void acyclicInheritedBySubFlowRejectsCycleInChild() {
    IllegalStateException e =
        assertInitFails(AcyclicParentFlow.class, SubFlowIntroducingStepCycle.class);
    assertTrue(e.getMessage().contains("SubFlowIntroducingStepCycle"), e.getMessage());
    assertTrue(e.getMessage().contains("s1 -> s2 -> s1"), e.getMessage());
  }

  @Test
  void acyclicInheritedAcrossMultiLevelHierarchy() {
    IllegalStateException e =
        assertInitFails(
            AcyclicParentFlow.class,
            MiddleInheritedAcyclicFlow.class,
            GrandChildIntroducingStepCycle.class);
    assertTrue(e.getMessage().contains("GrandChildIntroducingStepCycle"), e.getMessage());
    assertTrue(e.getMessage().contains("s1 -> s2 -> s1"), e.getMessage());
  }

  @Test
  void acyclicChildBypassingUnreachableParentCycleAndDynamicFactoryIsValid() throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(CyclicParentWithCleanEntry.class);
      flower.registerFlow(AcyclicChildBypassingParentCycle.class);
      flower.initialize();

      FlowExec<AcyclicChildBypassingParentCycle> exec =
          flower.getFlowExec(AcyclicChildBypassingParentCycle.class);
      AcyclicChildBypassingParentCycle state = new AcyclicChildBypassingParentCycle();
      exec.runFlow(state).getFuture().get(5, TimeUnit.SECONDS);
      assertEquals("clean", state.result);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void callingAcyclicAndProvablyAcyclicChildFlowsInDiamondDagAndFlowRepoToCyclicFlowIsValid()
      throws Exception {
    Flower flower = new Flower();
    try {
      flower.registerFlow(UnannotatedSelfLoopFlow.class);
      flower.registerFlow(SharedLeafDagFlow.class);
      flower.registerFlow(ExplicitAcyclicChildFlow.class);
      flower.registerFlow(UnannotatedProvablyAcyclicChildFlow.class);
      flower.registerFlow(RootCompositeAcyclicFlow.class);
      flower.initialize();

      FlowExec<RootCompositeAcyclicFlow> exec =
          flower.getFlowExec(RootCompositeAcyclicFlow.class);
      RootCompositeAcyclicFlow state = new RootCompositeAcyclicFlow();
      exec.runFlow(state).getFuture().get(5, TimeUnit.SECONDS);
      assertEquals(3, state.leafRuns);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void inheritedDynamicFactoryRejectedUnlessOverriddenWithAcyclicFactory() {
    IllegalStateException inheritedDynamic =
        assertInitFails(
            GenericDynamicFactoryParentFlow.class, SubFlowInheritingDynamicFactory.class);
    assertTrue(
        inheritedDynamic.getMessage().contains("SubFlowInheritingDynamicFactory"),
        inheritedDynamic.getMessage());
    assertTrue(
        inheritedDynamic.getMessage().contains("dynamic @FlowFactory"),
        inheritedDynamic.getMessage());

    Flower validOverrideFlower = new Flower();
    try {
      validOverrideFlower.registerFlow(SharedLeafDagFlow.class);
      validOverrideFlower.registerFlow(GenericDynamicFactoryParentFlow.class);
      validOverrideFlower.registerFlow(SubFlowOverridingWithAcyclicFactory.class);
      validOverrideFlower.initialize();
    } finally {
      validOverrideFlower.shutdownScheduler();
    }

    IllegalStateException cyclicOverride =
        assertInitFails(
            UnannotatedSelfLoopFlow.class,
            GenericDynamicFactoryParentFlow.class,
            SubFlowOverridingWithCyclicFactory.class);
    assertTrue(
        cyclicOverride.getMessage().contains("SubFlowOverridingWithCyclicFactory"),
        cyclicOverride.getMessage());
    assertTrue(
        cyclicOverride.getMessage().contains("UnannotatedSelfLoopFlow"),
        cyclicOverride.getMessage());
    assertTrue(cyclicOverride.getMessage().contains("loop -> loop"), cyclicOverride.getMessage());
  }

  @Test
  void callingDirectCyclicChildFlowRejected() {
    IllegalStateException e =
        assertInitFails(UnannotatedSelfLoopFlow.class, AcyclicCallingCyclicChildFlow.class);
    assertTrue(e.getMessage().contains("AcyclicCallingCyclicChildFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("UnannotatedSelfLoopFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("loop -> loop"), e.getMessage());
  }

  @Test
  void callingTransitiveCyclicGrandChildFlowRejected() {
    IllegalStateException e =
        assertInitFails(
            UnannotatedSelfLoopFlow.class,
            MiddleCallingCyclicChildFlow.class,
            AcyclicCallingMiddleToCyclicFlow.class);
    assertTrue(e.getMessage().contains("AcyclicCallingMiddleToCyclicFlow"), e.getMessage());
    assertTrue(
        e.getMessage()
            .contains(
                "MiddleCallingCyclicChildFlow (step callLeaf) -> "
                    + UnannotatedSelfLoopFlow.class.getCanonicalName()),
        e.getMessage());
    assertTrue(e.getMessage().contains("loop -> loop"), e.getMessage());
  }

  @Test
  void dynamicFlowFactoryDirectlyOnAcyclicFlowRejected() {
    IllegalStateException e = assertInitFails(DirectDynamicFactoryAcyclicFlow.class);
    assertTrue(e.getMessage().contains("DirectDynamicFactoryAcyclicFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("dynamic @FlowFactory"), e.getMessage());
    assertTrue(e.getMessage().contains("dynFactory"), e.getMessage());
  }

  @Test
  void dynamicFlowFactoryTransitivelyInChildFlowRejected() {
    IllegalStateException e =
        assertInitFails(
            UnannotatedChildWithDynamicFactory.class, AcyclicCallingDynamicChildFlow.class);
    assertTrue(e.getMessage().contains("AcyclicCallingDynamicChildFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("UnannotatedChildWithDynamicFactory"), e.getMessage());
    assertTrue(e.getMessage().contains("dynamic @FlowFactory"), e.getMessage());
  }

  @Test
  void directSelfRecursiveFlowCallRejected() {
    IllegalStateException e = assertInitFails(SelfRecursiveAcyclicFlow.class);
    assertTrue(e.getMessage().contains("cycle in the Flow call graph"), e.getMessage());
    assertTrue(
        e.getMessage()
            .contains(
                SelfRecursiveAcyclicFlow.class.getCanonicalName()
                    + " (step s1) -> "
                    + SelfRecursiveAcyclicFlow.class.getCanonicalName()),
        e.getMessage());
  }

  @Test
  void mutualRecursiveFlowCallCycleRejected() {
    IllegalStateException e =
        assertInitFails(MutualCycleFlowA.class, MutualCycleFlowB.class, MutualCycleFlowC.class);
    assertTrue(e.getMessage().contains("cycle in the Flow call graph"), e.getMessage());
    assertTrue(e.getMessage().contains("MutualCycleFlowA (step callB) -> "), e.getMessage());
    assertTrue(e.getMessage().contains("MutualCycleFlowB (step callC) -> "), e.getMessage());
    assertTrue(e.getMessage().contains("MutualCycleFlowC (step callA) -> "), e.getMessage());
  }

  @Test
  void downstreamLassoFlowCallCycleRejected() {
    IllegalStateException e =
        assertInitFails(LassoEntryAcyclicFlow.class, LassoCycleNode1.class, LassoCycleNode2.class);
    assertTrue(e.getMessage().contains("LassoEntryAcyclicFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("cycle in the Flow call graph"), e.getMessage());
    assertTrue(e.getMessage().contains("LassoCycleNode1"), e.getMessage());
    assertTrue(e.getMessage().contains("LassoCycleNode2"), e.getMessage());
  }

  @Test
  void polymorphicFlowFactoryWithAcyclicRegisteredSubtypeIsValid() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(PolySuperFlow.class);
      flower.registerFlow(PolyValidSubFlow.class);
      flower.registerFlow(PolyCallerAcyclicFlow.class);
      flower.initialize();
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void polymorphicFlowFactoryRejectedWhenRegisteredSubtypeHasStepCycle() {
    IllegalStateException e =
        assertInitFails(
            PolySuperFlow.class, PolyCyclicStepSubFlow.class, PolyCallerAcyclicFlow.class);
    assertTrue(e.getMessage().contains("PolyCallerAcyclicFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("PolyCyclicStepSubFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("subtype of"), e.getMessage());
    assertTrue(e.getMessage().contains("run -> run"), e.getMessage());
  }

  @Test
  void polymorphicFlowFactoryRejectedWhenRegisteredSubtypeCreatesCallGraphCycle() {
    IllegalStateException e =
        assertInitFails(
            PolySuperFlow.class, PolyRecursiveSubFlow.class, PolyCallerAcyclicFlow.class);
    assertTrue(e.getMessage().contains("cycle in the Flow call graph"), e.getMessage());
    assertTrue(e.getMessage().contains("PolyRecursiveSubFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("subtype of"), e.getMessage());
  }

  @Test
  void subFlowCallingOwnSuperFlowRejectedAsPolymorphicSelfCycle() {
    IllegalStateException e =
        assertInitFails(PolySuperFlow.class, AcyclicSubFlowCallingOwnSuperFlow.class);
    assertTrue(e.getMessage().contains("cycle in the Flow call graph"), e.getMessage());
    assertTrue(e.getMessage().contains("AcyclicSubFlowCallingOwnSuperFlow"), e.getMessage());
    assertTrue(e.getMessage().contains("subtype of"), e.getMessage());
  }

  @Test
  void parameterizedGenericChildFlowValidatedProperly() {
    Flower okFlower = new Flower();
    try {
      okFlower.registerFlow(ParameterizedDagChildFlow.class);
      okFlower.registerFlow(AcyclicCallingParameterizedChildFlow.class);
      okFlower.initialize();
    } finally {
      okFlower.shutdownScheduler();
    }

    IllegalStateException cyclic =
        assertInitFails(
            ParameterizedCyclicChildFlow.class, AcyclicCallingParameterizedCyclicChildFlow.class);
    assertTrue(cyclic.getMessage().contains("ParameterizedCyclicChildFlow"), cyclic.getMessage());
    assertTrue(cyclic.getMessage().contains("s1 -> s1"), cyclic.getMessage());
  }

  @Test
  void genericSubtypeWithIncompatibleTypeArgIgnoredWhileCompatibleSubtypeValidated() {
    Flower okFlower = new Flower();
    try {
      okFlower.registerFlow(ParameterizedDagChildFlow.class);
      okFlower.registerFlow(CyclicIntegerGenericChildFlow.class);
      okFlower.registerFlow(AcyclicCallingParameterizedChildFlow.class);
      okFlower.initialize();
    } finally {
      okFlower.shutdownScheduler();
    }

    IllegalStateException cyclicString =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicStringGenericChildFlow.class,
            AcyclicCallingParameterizedChildFlow.class);
    assertTrue(
        cyclicString.getMessage().contains("CyclicStringGenericChildFlow"),
        cyclicString.getMessage());
    assertTrue(cyclicString.getMessage().contains("s1 -> s1"), cyclicString.getMessage());
  }

  @Test
  void openBoundedWildcardAndDiagonalGenericSubtypesMatchedAccurately() {
    IllegalStateException openMatch =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicOpenGenericChildFlow.class,
            AcyclicCallingParameterizedChildFlow.class);
    assertTrue(
        openMatch.getMessage().contains("CyclicOpenGenericChildFlow"), openMatch.getMessage());

    Flower boundedMismatch = new Flower();
    try {
      boundedMismatch.registerFlow(ParameterizedDagChildFlow.class);
      boundedMismatch.registerFlow(CyclicNumberBoundedGenericChildFlow.class);
      boundedMismatch.registerFlow(AcyclicCallingParameterizedChildFlow.class);
      boundedMismatch.initialize();
    } finally {
      boundedMismatch.shutdownScheduler();
    }

    IllegalStateException wildcardNumberMatch =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicNumberBoundedGenericChildFlow.class,
            AcyclicCallingWildcardNumberChildFlow.class);
    assertTrue(
        wildcardNumberMatch.getMessage().contains("CyclicNumberBoundedGenericChildFlow"),
        wildcardNumberMatch.getMessage());

    Flower wildcardStringMismatch = new Flower();
    try {
      wildcardStringMismatch.registerFlow(ParameterizedDagChildFlow.class);
      wildcardStringMismatch.registerFlow(CyclicStringGenericChildFlow.class);
      wildcardStringMismatch.registerFlow(AcyclicCallingWildcardNumberChildFlow.class);
      wildcardStringMismatch.initialize();
    } finally {
      wildcardStringMismatch.shutdownScheduler();
    }

    Flower diagonalMismatch = new Flower();
    try {
      diagonalMismatch.registerFlow(PairGenericBaseFlow.class);
      diagonalMismatch.registerFlow(CyclicDiagonalPairChildFlow.class);
      diagonalMismatch.registerFlow(AcyclicCallingDistinctPairFlow.class);
      diagonalMismatch.initialize();
    } finally {
      diagonalMismatch.shutdownScheduler();
    }

    IllegalStateException diagonalMatch =
        assertInitFails(
            PairGenericBaseFlow.class,
            CyclicDiagonalPairChildFlow.class,
            AcyclicCallingMatchingPairFlow.class);
    assertTrue(
        diagonalMatch.getMessage().contains("CyclicDiagonalPairChildFlow"),
        diagonalMatch.getMessage());
  }

  @Test
  void inheritedGenericStepCallerSpecializesTypeArgumentForSubtypeMatching() {
    Flower okFlower = new Flower();
    try {
      okFlower.registerFlow(ParameterizedDagChildFlow.class);
      okFlower.registerFlow(CyclicIntegerGenericChildFlow.class);
      okFlower.registerFlow(GenericCallerBaseFlow.class);
      okFlower.registerFlow(StringSpecializedCallerFlow.class);
      okFlower.initialize();
    } finally {
      okFlower.shutdownScheduler();
    }

    IllegalStateException cyclicString =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicStringGenericChildFlow.class,
            GenericCallerBaseFlow.class,
            StringSpecializedCallerFlow.class);
    assertTrue(
        cyclicString.getMessage().contains("CyclicStringGenericChildFlow"),
        cyclicString.getMessage());
  }

  @Test
  void unnamedMethodLocalFlowWithoutAcyclicOptInInitializesAlongsideOtherFlows() throws Exception {
    @FlowType(firstStep = "s1")
    class UnnamedLocalCyclicFlow {
      @State int count = 0;

      @SimpleStepFunction
      static Transition s1(
          @In int count,
          @Out(to = "count") OutPrm<Integer> nextCount,
          @StepRef Transition s1,
          @Terminal Transition end) {
        int updated = count + 1;
        nextCount.setOutValue(updated);
        return updated < 2 ? s1 : end;
      }
    }

    assertTrue(UnnamedLocalCyclicFlow.class.getCanonicalName() == null);

    Flower flower = new Flower();
    try {
      flower.registerFlow(UnnamedLocalCyclicFlow.class);
      flower.registerFlow(UnannotatedSelfLoopFlow.class);
      flower.initialize();

      FlowExec<UnnamedLocalCyclicFlow> exec = flower.getFlowExec(UnnamedLocalCyclicFlow.class);
      UnnamedLocalCyclicFlow result =
          exec.runFlow(new UnnamedLocalCyclicFlow()).getFuture().get(5, TimeUnit.SECONDS);
      assertEquals(2, result.count);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void unnamedMethodLocalFlowWorksAlongsideAcyclicFlowsAndReportsClassNameOnFailure() {
    @FlowType(firstStep = "s1")
    class UnnamedLocalFlow {
      @SimpleStepFunction
      static Transition s1(@Terminal Transition end) {
        return end;
      }
    }

    assertTrue(UnnamedLocalFlow.class.getCanonicalName() == null);

    Flower okFlower = new Flower();
    try {
      okFlower.registerFlow(UnnamedLocalFlow.class);
      okFlower.registerFlow(DiamondAcyclicFlow.class);
      okFlower.initialize();
    } finally {
      okFlower.shutdownScheduler();
    }

    @FlowType(firstStep = "s1", acyclic = true)
    class UnnamedAcyclicBrokenLocalFlow {
      @SimpleStepFunction
      static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
        return end;
      }
    }

    IllegalStateException e =
        assertInitFails(UnnamedAcyclicBrokenLocalFlow.class, DiamondAcyclicFlow.class);
    assertTrue(
        e.getMessage().contains(UnnamedAcyclicBrokenLocalFlow.class.getName()), e.getMessage());
    assertTrue(e.getMessage().contains("s1 -> s1"), e.getMessage());
  }

  @Test
  void transitiveGenericForwardingAndMemoizationPreserveTypeArgumentsAndCatchExpandingCycles() {
    Flower okStringChain = new Flower();
    try {
      okStringChain.registerFlow(ParameterizedDagChildFlow.class);
      okStringChain.registerFlow(CyclicIntegerGenericChildFlow.class);
      okStringChain.registerFlow(MidGenericForwardingFlow.class);
      okStringChain.registerFlow(AAcyclicStringForwardingRootFlow.class);
      okStringChain.initialize();
    } finally {
      okStringChain.shutdownScheduler();
    }

    IllegalStateException sharedMidCaughtForIntegerCaller =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicIntegerGenericChildFlow.class,
            MidGenericForwardingFlow.class,
            AAcyclicStringForwardingRootFlow.class,
            ZAcyclicIntegerForwardingRootFlow.class);
    assertTrue(
        sharedMidCaughtForIntegerCaller.getMessage().contains("ZAcyclicIntegerForwardingRootFlow"),
        sharedMidCaughtForIntegerCaller.getMessage());
    assertTrue(
        sharedMidCaughtForIntegerCaller.getMessage().contains("CyclicIntegerGenericChildFlow"),
        sharedMidCaughtForIntegerCaller.getMessage());

    IllegalStateException expandingCycle = assertInitFails(InfiniteExpandingGenericFlow.class);
    assertTrue(
        expandingCycle.getMessage().contains("cycle in the Flow call graph"),
        expandingCycle.getMessage());
  }

  @Test
  void rawSubclassesValidatedForUnboundedWildcardAndRawTargetsButIgnoredWhenUnchecked() {
    IllegalStateException unboundedWildRejected =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicRawGenericChildFlow.class,
            AcyclicCallingUnboundedWildcardChildFlow.class);
    assertTrue(
        unboundedWildRejected.getMessage().contains("CyclicRawGenericChildFlow"),
        unboundedWildRejected.getMessage());
    assertTrue(
        unboundedWildRejected.getMessage().contains("s1 -> s1"),
        unboundedWildRejected.getMessage());

    IllegalStateException rawPairWildRejected =
        assertInitFails(
            PairGenericBaseFlow.class,
            CyclicRawPairChildFlow.class,
            AcyclicCallingUnboundedPairWildcardFlow.class);
    assertTrue(
        rawPairWildRejected.getMessage().contains("CyclicRawPairChildFlow"),
        rawPairWildRejected.getMessage());

    IllegalStateException rawTargetRejected =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicRawGenericChildFlow.class,
            AcyclicCallingRawTargetChildFlow.class);
    assertTrue(
        rawTargetRejected.getMessage().contains("CyclicRawGenericChildFlow"),
        rawTargetRejected.getMessage());

    Flower concreteStringTargetIgnoresRaw = new Flower();
    try {
      concreteStringTargetIgnoresRaw.registerFlow(ParameterizedDagChildFlow.class);
      concreteStringTargetIgnoresRaw.registerFlow(CyclicRawGenericChildFlow.class);
      concreteStringTargetIgnoresRaw.registerFlow(AcyclicCallingParameterizedChildFlow.class);
      concreteStringTargetIgnoresRaw.initialize();
    } finally {
      concreteStringTargetIgnoresRaw.shutdownScheduler();
    }

    Flower boundedWildTargetIgnoresRaw = new Flower();
    try {
      boundedWildTargetIgnoresRaw.registerFlow(ParameterizedDagChildFlow.class);
      boundedWildTargetIgnoresRaw.registerFlow(CyclicRawGenericChildFlow.class);
      boundedWildTargetIgnoresRaw.registerFlow(AcyclicCallingWildcardNumberChildFlow.class);
      boundedWildTargetIgnoresRaw.initialize();
    } finally {
      boundedWildTargetIgnoresRaw.shutdownScheduler();
    }

    IllegalStateException boundedBaseUnboundedWildRejected =
        assertInitFails(
            BoundedNumberBaseFlow.class,
            CyclicRawBoundedChildFlow.class,
            AcyclicCallingBoundedBaseUnboundedWildFlow.class);
    assertTrue(
        boundedBaseUnboundedWildRejected.getMessage().contains("CyclicRawBoundedChildFlow"),
        boundedBaseUnboundedWildRejected.getMessage());

    Flower boundedBaseExplicitWildIgnoresRaw = new Flower();
    try {
      boundedBaseExplicitWildIgnoresRaw.registerFlow(BoundedNumberBaseFlow.class);
      boundedBaseExplicitWildIgnoresRaw.registerFlow(CyclicRawBoundedChildFlow.class);
      boundedBaseExplicitWildIgnoresRaw.registerFlow(
          AcyclicCallingBoundedBaseExplicitWildFlow.class);
      boundedBaseExplicitWildIgnoresRaw.initialize();
    } finally {
      boundedBaseExplicitWildIgnoresRaw.shutdownScheduler();
    }
  }

  @Test
  void nestedGenericInvarianceDistinguishedFromWildcardContainment() {
    Flower invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen = new Flower();
    try {
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.registerFlow(
          ParameterizedDagChildFlow.class);
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.registerFlow(
          CyclicIntListChildFlow.class);
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.registerFlow(
          CyclicWildIntListChildFlow.class);
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.registerFlow(
          CyclicPlainOpenListChildFlow.class);
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.registerFlow(
          AcyclicCallingInvariantNestedWildListFlow.class);
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.initialize();
    } finally {
      invariantNestedWildIgnoresConcreteAndNarrowerWildAndPlainOpen.shutdownScheduler();
    }

    IllegalStateException exactNestedWildRejected =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicWildNumberListChildFlow.class,
            AcyclicCallingInvariantNestedWildListFlow.class);
    assertTrue(
        exactNestedWildRejected.getMessage().contains("CyclicWildNumberListChildFlow"),
        exactNestedWildRejected.getMessage());

    IllegalStateException openWildListRejected =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicWildOpenListChildFlow.class,
            AcyclicCallingInvariantNestedWildListFlow.class);
    assertTrue(
        openWildListRejected.getMessage().contains("CyclicWildOpenListChildFlow"),
        openWildListRejected.getMessage());

    IllegalStateException outerWildCovariantListRejected =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicIntListChildFlow.class,
            AcyclicCallingOuterWildNestedWildListFlow.class);
    assertTrue(
        outerWildCovariantListRejected.getMessage().contains("CyclicIntListChildFlow"),
        outerWildCovariantListRejected.getMessage());

    Flower capturedForwardingIgnoresStringList = new Flower();
    try {
      capturedForwardingIgnoresStringList.registerFlow(ParameterizedDagChildFlow.class);
      capturedForwardingIgnoresStringList.registerFlow(CyclicStringListChildFlow.class);
      capturedForwardingIgnoresStringList.registerFlow(MidNestedListForwardingFlow.class);
      capturedForwardingIgnoresStringList.registerFlow(
          AcyclicWildcardForwardingNestedListRootFlow.class);
      capturedForwardingIgnoresStringList.initialize();
    } finally {
      capturedForwardingIgnoresStringList.shutdownScheduler();
    }

    IllegalStateException capturedForwardingRejectsIntList =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            CyclicIntListChildFlow.class,
            MidNestedListForwardingFlow.class,
            AcyclicWildcardForwardingNestedListRootFlow.class);
    assertTrue(
        capturedForwardingRejectsIntList.getMessage().contains("CyclicIntListChildFlow"),
        capturedForwardingRejectsIntList.getMessage());
  }

  @Test
  void recursiveTypeBindingsRejectedByOccursCheckWithoutStackOverflow() {
    Flower impossibleRecursiveShapesIgnored = new Flower();
    try {
      impossibleRecursiveShapesIgnored.registerFlow(TripleDagBaseFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(QuadDagBaseFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(CyclicDiagonalTripleFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(CyclicPairDiagonalQuadFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(AcyclicCallingRecursiveTripleFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(AcyclicCallingReverseRecursiveTripleFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(AcyclicCallingIndirectRecursiveQuadFlow.class);
      impossibleRecursiveShapesIgnored.registerFlow(
          AcyclicCallingWildcardAndArrayRecursiveTripleFlow.class);
      impossibleRecursiveShapesIgnored.initialize();
    } finally {
      impossibleRecursiveShapesIgnored.shutdownScheduler();
    }

    IllegalStateException validDiagonalCaught =
        assertInitFails(
            TripleDagBaseFlow.class,
            CyclicDiagonalTripleFlow.class,
            AcyclicCallingCompatibleDiagonalTripleFlow.class);
    assertTrue(
        validDiagonalCaught.getMessage().contains("CyclicDiagonalTripleFlow"),
        validDiagonalCaught.getMessage());

    IllegalStateException twoHopExpandingCycleCaught =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            TwoHopExpandingMidFlow.class,
            TwoHopExpandingRootFlow.class);
    assertTrue(
        twoHopExpandingCycleCaught.getMessage().contains("cycle in the Flow call graph"),
        twoHopExpandingCycleCaught.getMessage());
  }

  @Test
  void wildcardConstraintsRetainedAcrossArgumentsInBothOrdersAndBounds() {
    Flower incompatibleDiagonalConstraintsIgnored = new Flower();
    try {
      incompatibleDiagonalConstraintsIgnored.registerFlow(PairDagBaseFlow.class);
      incompatibleDiagonalConstraintsIgnored.registerFlow(CyclicDiagonalPairFlow.class);
      incompatibleDiagonalConstraintsIgnored.registerFlow(CyclicIntCharSeqPairFlow.class);
      incompatibleDiagonalConstraintsIgnored.registerFlow(
          AcyclicCallingDisjointWildcardPairFlows.class);
      incompatibleDiagonalConstraintsIgnored.initialize();
    } finally {
      incompatibleDiagonalConstraintsIgnored.shutdownScheduler();
    }

    IllegalStateException compatibleUpperRejected =
        assertInitFails(
            PairDagBaseFlow.class,
            CyclicDiagonalPairFlow.class,
            AcyclicCallingCompatibleUpperPairFlow.class);
    assertTrue(
        compatibleUpperRejected.getMessage().contains("CyclicDiagonalPairFlow"),
        compatibleUpperRejected.getMessage());

    IllegalStateException compatibleLowerRejected =
        assertInitFails(
            PairDagBaseFlow.class,
            CyclicDiagonalPairFlow.class,
            AcyclicCallingCompatibleLowerPairFlow.class);
    assertTrue(
        compatibleLowerRejected.getMessage().contains("CyclicDiagonalPairFlow"),
        compatibleLowerRejected.getMessage());

    Flower incompatibleVarUpperIgnored = new Flower();
    try {
      incompatibleVarUpperIgnored.registerFlow(PairDagBaseFlow.class);
      incompatibleVarUpperIgnored.registerFlow(CyclicIntCharSeqPairFlow.class);
      incompatibleVarUpperIgnored.registerFlow(AcyclicCallingVarUpperPairFlow.class);
      incompatibleVarUpperIgnored.initialize();
    } finally {
      incompatibleVarUpperIgnored.shutdownScheduler();
    }

    IllegalStateException compatibleStringSubVarRejected =
        assertInitFails(
            PairDagBaseFlow.class,
            CyclicStringCharSeqPairFlow.class,
            AcyclicCallingVarUpperPairFlow.class);
    assertTrue(
        compatibleStringSubVarRejected.getMessage().contains("CyclicStringCharSeqPairFlow"),
        compatibleStringSubVarRejected.getMessage());
  }

  @Test
  void wildcardConstraintsSurviveForwardingThroughGenericChildFactories() {
    Flower upperForwardingIgnoresIncompatibleLeaves = new Flower();
    try {
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(ParameterizedDagChildFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(LeafDagBaseFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(PairDagBaseFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(CyclicStringLeafFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(CyclicDiagonalPairFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(MidConstrainedForwardingFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(MidDiagonalForwardingFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.registerFlow(
          AcyclicWildcardForwardingUpperRootFlow.class);
      upperForwardingIgnoresIncompatibleLeaves.initialize();
    } finally {
      upperForwardingIgnoresIncompatibleLeaves.shutdownScheduler();
    }

    Flower capturedSameVarPairIgnoresMixedNumbers = new Flower();
    try {
      capturedSameVarPairIgnoresMixedNumbers.registerFlow(ParameterizedDagChildFlow.class);
      capturedSameVarPairIgnoresMixedNumbers.registerFlow(PairDagBaseFlow.class);
      capturedSameVarPairIgnoresMixedNumbers.registerFlow(CyclicMixedNumberPairFlow.class);
      capturedSameVarPairIgnoresMixedNumbers.registerFlow(MidSameVarPairForwardingFlow.class);
      capturedSameVarPairIgnoresMixedNumbers.registerFlow(
          AcyclicWildcardForwardingUpperRootFlow.class);
      capturedSameVarPairIgnoresMixedNumbers.initialize();
    } finally {
      capturedSameVarPairIgnoresMixedNumbers.shutdownScheduler();
    }

    IllegalStateException upperForwardingCatchesIntegerLeaf =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            LeafDagBaseFlow.class,
            CyclicIntegerLeafFlow.class,
            MidConstrainedForwardingFlow.class,
            AcyclicWildcardForwardingUpperRootFlow.class);
    assertTrue(
        upperForwardingCatchesIntegerLeaf.getMessage().contains("CyclicIntegerLeafFlow"),
        upperForwardingCatchesIntegerLeaf.getMessage());

    Flower lowerForwardingIgnoresNonSupertypes = new Flower();
    try {
      lowerForwardingIgnoresNonSupertypes.registerFlow(ParameterizedDagChildFlow.class);
      lowerForwardingIgnoresNonSupertypes.registerFlow(LeafDagBaseFlow.class);
      lowerForwardingIgnoresNonSupertypes.registerFlow(CyclicStringLeafFlow.class);
      lowerForwardingIgnoresNonSupertypes.registerFlow(CyclicDoubleLeafFlow.class);
      lowerForwardingIgnoresNonSupertypes.registerFlow(MidConstrainedForwardingFlow.class);
      lowerForwardingIgnoresNonSupertypes.registerFlow(
          AcyclicWildcardForwardingLowerRootFlow.class);
      lowerForwardingIgnoresNonSupertypes.initialize();
    } finally {
      lowerForwardingIgnoresNonSupertypes.shutdownScheduler();
    }

    IllegalStateException lowerForwardingCatchesNumberLeaf =
        assertInitFails(
            ParameterizedDagChildFlow.class,
            LeafDagBaseFlow.class,
            CyclicNumberLeafFlow.class,
            MidConstrainedForwardingFlow.class,
            AcyclicWildcardForwardingLowerRootFlow.class);
    assertTrue(
        lowerForwardingCatchesNumberLeaf.getMessage().contains("CyclicNumberLeafFlow"),
        lowerForwardingCatchesNumberLeaf.getMessage());
  }

  @Test
  void deepBinaryWildcardDagMemoizesEquivalentCapturesWithoutExponentialBlowup() {
    Class<?>[] dagClasses =
        new Class<?>[] {
          LeafDagBaseFlow.class,
          CyclicStringLeafFlow.class,
          WildDagL24Flow.class,
          WildDagL23Flow.class,
          WildDagL22Flow.class,
          WildDagL21Flow.class,
          WildDagL20Flow.class,
          WildDagL19Flow.class,
          WildDagL18Flow.class,
          WildDagL17Flow.class,
          WildDagL16Flow.class,
          WildDagL15Flow.class,
          WildDagL14Flow.class,
          WildDagL13Flow.class,
          WildDagL12Flow.class,
          WildDagL11Flow.class,
          WildDagL10Flow.class,
          WildDagL09Flow.class,
          WildDagL08Flow.class,
          WildDagL07Flow.class,
          WildDagL06Flow.class,
          WildDagL05Flow.class,
          WildDagL04Flow.class,
          WildDagL03Flow.class,
          WildDagL02Flow.class,
          WildDagL01Flow.class,
          WildDagRootFlow.class
        };

    // 2^24 = 16,777,216 paths; canonical capture memoization validates each level once.
    Flower acyclicDag = new Flower();
    try {
      for (Class<?> c : dagClasses) {
        acyclicDag.registerFlow(c);
      }
      acyclicDag.initialize();
    } finally {
      acyclicDag.shutdownScheduler();
    }

    Class<?>[] dagWithCompatibleCyclicLeaf = new Class<?>[dagClasses.length + 1];
    System.arraycopy(dagClasses, 0, dagWithCompatibleCyclicLeaf, 0, dagClasses.length);
    dagWithCompatibleCyclicLeaf[dagClasses.length] = CyclicIntegerLeafFlow.class;
    IllegalStateException leafCycleCaught = assertInitFails(dagWithCompatibleCyclicLeaf);
    assertTrue(
        leafCycleCaught.getMessage().contains("CyclicIntegerLeafFlow"),
        leafCycleCaught.getMessage());
  }

  @Test
  void memoizedSpecializationDoesNotMaskCallGraphCycleBackToActiveAncestor() {
    // Same-root order: Step 1 validates and memoizes MemoBridgeFlow cleanly, then Step 2 enters
    // MemoGenericHubFlow<Integer> -> MemoLoopIntegerDispatchFlow -> MemoBridgeFlow -> MemoGenericHubFlow.
    IllegalStateException sameRootCycleCaught =
        assertInitFails(
            MemoDispatchBaseFlow.class,
            MemoSafeStringDispatchFlow.class,
            MemoLoopIntegerDispatchFlow.class,
            MemoGenericHubFlow.class,
            MemoBridgeFlow.class,
            MemoCycleRootBridgeFirstFlow.class);
    assertTrue(
        sameRootCycleCaught.getMessage().contains("cycle in the Flow call graph"),
        sameRootCycleCaught.getMessage());

    // Cross-root order: AMemoBridgeOnlyRootFlow sorts first and memoizes MemoBridgeFlow before
    // ZMemoIntegerRootFlow validates MemoGenericHubFlow<Integer>.
    IllegalStateException crossRootCycleCaught =
        assertInitFails(
            MemoDispatchBaseFlow.class,
            MemoSafeStringDispatchFlow.class,
            MemoLoopIntegerDispatchFlow.class,
            MemoGenericHubFlow.class,
            MemoBridgeFlow.class,
            AMemoBridgeOnlyRootFlow.class,
            ZMemoIntegerRootFlow.class);
    assertTrue(
        crossRootCycleCaught.getMessage().contains("cycle in the Flow call graph"),
        crossRootCycleCaught.getMessage());

    // Without the looping Integer dispatch subtype, both roots succeed cleanly.
    Flower acyclicBothRoots = new Flower();
    try {
      acyclicBothRoots.registerFlow(MemoDispatchBaseFlow.class);
      acyclicBothRoots.registerFlow(MemoSafeStringDispatchFlow.class);
      acyclicBothRoots.registerFlow(MemoSafeIntegerDispatchFlow.class);
      acyclicBothRoots.registerFlow(MemoGenericHubFlow.class);
      acyclicBothRoots.registerFlow(MemoBridgeFlow.class);
      acyclicBothRoots.registerFlow(AMemoBridgeOnlyRootFlow.class);
      acyclicBothRoots.registerFlow(ZMemoIntegerRootFlow.class);
      acyclicBothRoots.initialize();
    } finally {
      acyclicBothRoots.shutdownScheduler();
    }
  }

  @Test
  void rawCallerAndRawSubclassPreserveStaticFactoryTypeAndMethodBounds() {
    // 1. Concrete factory FlowFactoryPrm<LeafDagBaseFlow<String>> on generic Parent<T>:
    //    Neither raw Parent nor a raw subclass erases static step parameter LeafDagBaseFlow<String>,
    //    so incompatible CyclicIntegerLeafFlow is ignored while CyclicStringLeafFlow is caught.
    Flower concreteFactoryIgnoresIntLeaf = new Flower();
    try {
      concreteFactoryIgnoresIntLeaf.registerFlow(LeafDagBaseFlow.class);
      concreteFactoryIgnoresIntLeaf.registerFlow(CyclicIntegerLeafFlow.class);
      concreteFactoryIgnoresIntLeaf.registerFlow(RawCallerConcreteFactoryParentFlow.class);
      concreteFactoryIgnoresIntLeaf.registerFlow(RawSubOfConcreteFactoryParentFlow.class);
      concreteFactoryIgnoresIntLeaf.registerFlow(AcyclicCallingWildcardConcreteParentFlow.class);
      concreteFactoryIgnoresIntLeaf.registerFlow(AcyclicCallingExplicitRawConcreteParentFlow.class);
      concreteFactoryIgnoresIntLeaf.initialize();
    } finally {
      concreteFactoryIgnoresIntLeaf.shutdownScheduler();
    }

    IllegalStateException rawSubConcreteCatchesStringLeaf =
        assertInitFails(
            LeafDagBaseFlow.class,
            CyclicStringLeafFlow.class,
            RawCallerConcreteFactoryParentFlow.class,
            RawSubOfConcreteFactoryParentFlow.class,
            AcyclicCallingWildcardConcreteParentFlow.class);
    assertTrue(
        rawSubConcreteCatchesStringLeaf.getMessage().contains("CyclicStringLeafFlow"),
        rawSubConcreteCatchesStringLeaf.getMessage());

    IllegalStateException rawParentConcreteCatchesStringLeaf =
        assertInitFails(
            LeafDagBaseFlow.class,
            CyclicStringLeafFlow.class,
            RawCallerConcreteFactoryParentFlow.class,
            AcyclicCallingExplicitRawConcreteParentFlow.class);
    assertTrue(
        rawParentConcreteCatchesStringLeaf.getMessage().contains("CyclicStringLeafFlow"),
        rawParentConcreteCatchesStringLeaf.getMessage());

    // 2. Bounded method-variable factory <T extends Number> FlowFactoryPrm<LeafDagBaseFlow<T>>:
    //    Both raw Parent and a raw subclass preserve T extends Number, ignoring CyclicStringLeafFlow
    //    while catching CyclicIntegerLeafFlow.
    Flower boundedFactoryIgnoresStringLeaf = new Flower();
    try {
      boundedFactoryIgnoresStringLeaf.registerFlow(LeafDagBaseFlow.class);
      boundedFactoryIgnoresStringLeaf.registerFlow(CyclicStringLeafFlow.class);
      boundedFactoryIgnoresStringLeaf.registerFlow(RawEraseGenericParentFlow.class);
      boundedFactoryIgnoresStringLeaf.registerFlow(TypedIntegerEraseSubFlow.class);
      boundedFactoryIgnoresStringLeaf.registerFlow(RawEraseSubFlow.class);
      boundedFactoryIgnoresStringLeaf.registerFlow(AcyclicCallingWildcardRawParentFlow.class);
      boundedFactoryIgnoresStringLeaf.registerFlow(AcyclicCallingExplicitRawParentFlow.class);
      boundedFactoryIgnoresStringLeaf.initialize();
    } finally {
      boundedFactoryIgnoresStringLeaf.shutdownScheduler();
    }

    IllegalStateException rawSubBoundedCatchesIntLeaf =
        assertInitFails(
            LeafDagBaseFlow.class,
            CyclicIntegerLeafFlow.class,
            RawEraseGenericParentFlow.class,
            RawEraseSubFlow.class,
            AcyclicCallingWildcardRawParentFlow.class);
    assertTrue(
        rawSubBoundedCatchesIntLeaf.getMessage().contains("CyclicIntegerLeafFlow"),
        rawSubBoundedCatchesIntLeaf.getMessage());

    IllegalStateException rawParentBoundedCatchesIntLeaf =
        assertInitFails(
            LeafDagBaseFlow.class,
            CyclicIntegerLeafFlow.class,
            RawEraseGenericParentFlow.class,
            AcyclicCallingExplicitRawParentFlow.class);
    assertTrue(
        rawParentBoundedCatchesIntLeaf.getMessage().contains("CyclicIntegerLeafFlow"),
        rawParentBoundedCatchesIntLeaf.getMessage());
  }
}

@FlowType(firstStep = "start", acyclic = true)
class DiamondAcyclicFlow {
  @State final boolean takeLeft;
  @State String trace = "";

  DiamondAcyclicFlow(boolean takeLeft) {
    this.takeLeft = takeLeft;
  }

  @SimpleStepFunction
  static Transition start(
      @In boolean takeLeft,
      @Out OutPrm<String> trace,
      @StepRef Transition left,
      @StepRef Transition right) {
    trace.setOutValue("start");
    return takeLeft ? left : right;
  }

  @SimpleStepFunction
  static Transition left(@InOut InOutPrm<String> trace, @StepRef Transition merge) {
    trace.setOutValue(trace.getInValue() + "->left");
    return merge;
  }

  @SimpleStepFunction
  static Transition right(@InOut InOutPrm<String> trace, @StepRef Transition merge) {
    trace.setOutValue(trace.getInValue() + "->right");
    return merge;
  }

  @SimpleStepFunction
  static Transition merge(@InOut InOutPrm<String> trace, @StepRef Transition done) {
    trace.setOutValue(trace.getInValue() + "->merge");
    return done;
  }

  @SimpleStepFunction
  static Transition done(@InOut InOutPrm<String> trace, @Terminal Transition end) {
    trace.setOutValue(trace.getInValue() + "->done");
    return end;
  }
}

@FlowType(firstStep = "loop")
class UnannotatedSelfLoopFlow {
  @SimpleStepFunction
  static Transition loop(@StepRef Transition loop, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class UnannotatedRecursiveFlow {
  @SimpleStepFunction
  static Transition s1(
      @FlowFactory FlowFactoryPrm<UnannotatedRecursiveFlow> selfFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step1", acyclic = true)
class SelfLoopAcyclicFlow {
  @SimpleStepFunction
  static Transition step1(@StepRef Transition step1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "entry", acyclic = true)
class MultiStepCycleAcyclicFlow {
  @StepFunction(transit = "entryTransit")
  static void entry() {}

  @TransitFunction
  static Transition entryTransit(@StepRef Transition stepA) {
    return stepA;
  }

  @SimpleStepFunction
  static Transition stepA(@StepRef Transition stepB) {
    return stepB;
  }

  @SimpleStepFunction
  static Transition stepB(@StepRef Transition stepC, @Terminal Transition end) {
    return stepC;
  }

  @SimpleStepFunction
  static Transition stepC(@StepRef Transition stepA) {
    return stepA;
  }
}

@GlobalFunctionContainer
class AcyclicTestGlobals {
  @GlobalFunction
  static Transition hop(@StepRef Transition target) {
    return target;
  }
}

@FlowType(firstStep = "first", acyclic = true)
class GlobalCallStepCycleFlow {
  @SimpleStepCall(globalFunctionContainer = AcyclicTestGlobals.class, globalFunctionName = "hop")
  static Transition first(@StepRef(stepName = "second") Transition target) {
    return target;
  }

  @SimpleStepCall(globalFunctionContainer = AcyclicTestGlobals.class, globalFunctionName = "hop")
  static Transition second(@StepRef(stepName = "first") Transition target) {
    return target;
  }
}

@FlowType(firstStep = "s1", acyclic = true)
class AcyclicParentFlow {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s2) {
    return s2;
  }

  @SimpleStepFunction
  static Transition s2(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = AcyclicParentFlow.class)
class SubFlowIntroducingStepCycle extends AcyclicParentFlow {
  @SimpleStepFunction
  static Transition s2(@StepRef Transition s1) {
    return s1;
  }
}

@FlowType(extendz = AcyclicParentFlow.class)
class MiddleInheritedAcyclicFlow extends AcyclicParentFlow {}

@FlowType(extendz = MiddleInheritedAcyclicFlow.class)
class GrandChildIntroducingStepCycle extends MiddleInheritedAcyclicFlow {
  @SimpleStepFunction
  static Transition s2(@StepRef Transition s1) {
    return s1;
  }
}

@FlowType(firstStep = "cyclicEntry")
class CyclicParentWithCleanEntry {
  @State String result = "";

  @SimpleStepFunction
  static Transition cyclicEntry(
      @FlowFactory(dynamic = true) FlowFactoryPrm<CyclicParentWithCleanEntry> dynFactory,
      @StepRef Transition cyclicEntry) {
    return cyclicEntry;
  }

  @SimpleStepFunction
  static Transition cleanEntry(@Out OutPrm<String> result, @Terminal Transition end) {
    result.setOutValue("clean");
    return end;
  }
}

@FlowType(extendz = CyclicParentWithCleanEntry.class, firstStep = "cleanEntry", acyclic = true)
class AcyclicChildBypassingParentCycle extends CyclicParentWithCleanEntry {}

@FlowType(firstStep = "leaf")
class SharedLeafDagFlow {
  @State int value = 0;

  @SimpleStepFunction
  static Transition leaf(@Out OutPrm<Integer> value, @Terminal Transition end) {
    value.setOutValue(1);
    return end;
  }
}

@FlowType(firstStep = "runLeaf", acyclic = true)
class ExplicitAcyclicChildFlow {
  @State int value = 0;

  @SimpleStepFunction
  static CompletableFuture<Transition> runLeaf(
      @FlowFactory FlowFactoryPrm<SharedLeafDagFlow> leafFactory,
      @Out OutPrm<Integer> value,
      @Terminal Transition end) {
    return FuturesTool.transform(
        leafFactory.runChildFlow(new SharedLeafDagFlow()).getFuture(),
        leaf -> {
          value.setOutValue(leaf.value);
          return end;
        },
        FuturesTool.directExecutor());
  }
}

@FlowType(firstStep = "runLeaf")
class UnannotatedProvablyAcyclicChildFlow {
  @State int value = 0;

  @SimpleStepFunction
  static CompletableFuture<Transition> runLeaf(
      @FlowFactory FlowFactoryPrm<SharedLeafDagFlow> leafFactory,
      @Out OutPrm<Integer> value,
      @Terminal Transition end) {
    return FuturesTool.transform(
        leafFactory.runChildFlow(new SharedLeafDagFlow()).getFuture(),
        leaf -> {
          value.setOutValue(leaf.value);
          return end;
        },
        FuturesTool.directExecutor());
  }
}

@FlowType(firstStep = "step1", acyclic = true)
class RootCompositeAcyclicFlow {
  @State int leafRuns = 0;

  @SimpleStepFunction
  static CompletableFuture<Transition> step1(
      @FlowFactory FlowFactoryPrm<ExplicitAcyclicChildFlow> explicitChildFactory,
      @FlowFactory FlowFactoryPrm<UnannotatedProvablyAcyclicChildFlow> unannotatedChildFactory,
      @FlowRepo FlowRepoPrm<UnannotatedSelfLoopFlow> cyclicRepoAllowed,
      @InOut InOutPrm<Integer> leafRuns,
      @StepRef Transition step2) {
    CompletableFuture<ExplicitAcyclicChildFlow> f1 =
        explicitChildFactory.runChildFlow(new ExplicitAcyclicChildFlow()).getFuture();
    CompletableFuture<UnannotatedProvablyAcyclicChildFlow> f2 =
        unannotatedChildFactory.runChildFlow(new UnannotatedProvablyAcyclicChildFlow()).getFuture();
    return FuturesTool.transform(
        CompletableFuture.allOf(f1, f2),
        v -> {
          leafRuns.setOutValue(leafRuns.getInValue() + f1.join().value + f2.join().value);
          return step2;
        },
        FuturesTool.directExecutor());
  }

  @SimpleStepFunction
  static CompletableFuture<Transition> step2(
      @FlowFactory FlowFactoryPrm<SharedLeafDagFlow> leafFactory,
      @InOut InOutPrm<Integer> leafRuns,
      @Terminal Transition end) {
    return FuturesTool.transform(
        leafFactory.runChildFlow(new SharedLeafDagFlow()).getFuture(),
        leaf -> {
          leafRuns.setOutValue(leafRuns.getInValue() + leaf.value);
          return end;
        },
        FuturesTool.directExecutor());
  }
}

@FlowType(firstStep = "step1")
class GenericDynamicFactoryParentFlow<T> {
  @SimpleStepFunction
  static <T> Transition step1(
      @FlowFactory(dynamic = true) FlowFactoryPrm<T> factory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GenericDynamicFactoryParentFlow.class, acyclic = true)
class SubFlowInheritingDynamicFactory
    extends GenericDynamicFactoryParentFlow<SharedLeafDagFlow> {}

@FlowType(extendz = GenericDynamicFactoryParentFlow.class, acyclic = true)
class SubFlowOverridingWithAcyclicFactory
    extends GenericDynamicFactoryParentFlow<SharedLeafDagFlow> {
  @SimpleStepFunction(name = "step1")
  static Transition step1Override(
      @FlowFactory FlowFactoryPrm<SharedLeafDagFlow> factory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GenericDynamicFactoryParentFlow.class, acyclic = true)
class SubFlowOverridingWithCyclicFactory
    extends GenericDynamicFactoryParentFlow<UnannotatedSelfLoopFlow> {
  @SimpleStepFunction(name = "step1")
  static Transition step1Override(
      @FlowFactory FlowFactoryPrm<UnannotatedSelfLoopFlow> factory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callChild", acyclic = true)
class AcyclicCallingCyclicChildFlow {
  @SimpleStepFunction
  static Transition callChild(
      @FlowFactory FlowFactoryPrm<UnannotatedSelfLoopFlow> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callLeaf")
class MiddleCallingCyclicChildFlow {
  @SimpleStepFunction
  static Transition callLeaf(
      @FlowFactory FlowFactoryPrm<UnannotatedSelfLoopFlow> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callMiddle", acyclic = true)
class AcyclicCallingMiddleToCyclicFlow {
  @SimpleStepFunction
  static Transition callMiddle(
      @FlowFactory FlowFactoryPrm<MiddleCallingCyclicChildFlow> middleFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1", acyclic = true)
class DirectDynamicFactoryAcyclicFlow {
  @SimpleStepFunction
  static Transition s1(
      @FlowFactory(dynamic = true) FlowFactoryPrm<DirectDynamicFactoryAcyclicFlow> dynFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class UnannotatedChildWithDynamicFactory {
  @SimpleStepFunction
  static Transition s1(
      @FlowFactory(dynamic = true) FlowFactoryPrm<UnannotatedChildWithDynamicFactory> dynFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callChild", acyclic = true)
class AcyclicCallingDynamicChildFlow {
  @SimpleStepFunction
  static Transition callChild(
      @FlowFactory FlowFactoryPrm<UnannotatedChildWithDynamicFactory> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1", acyclic = true)
class SelfRecursiveAcyclicFlow {
  @SimpleStepFunction
  static Transition s1(
      @FlowFactory FlowFactoryPrm<SelfRecursiveAcyclicFlow> selfFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callB", acyclic = true)
class MutualCycleFlowA {
  @SimpleStepFunction
  static Transition callB(
      @FlowFactory FlowFactoryPrm<MutualCycleFlowB> bFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callC")
class MutualCycleFlowB {
  @SimpleStepFunction
  static Transition callC(
      @FlowFactory FlowFactoryPrm<MutualCycleFlowC> cFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callA")
class MutualCycleFlowC {
  @SimpleStepFunction
  static Transition callA(
      @FlowFactory FlowFactoryPrm<MutualCycleFlowA> aFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "start", acyclic = true)
class LassoEntryAcyclicFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<LassoCycleNode1> n1Factory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "toNode2")
class LassoCycleNode1 {
  @SimpleStepFunction
  static Transition toNode2(
      @FlowFactory FlowFactoryPrm<LassoCycleNode2> n2Factory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "toNode1")
class LassoCycleNode2 {
  @SimpleStepFunction
  static Transition toNode1(
      @FlowFactory FlowFactoryPrm<LassoCycleNode1> n1Factory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "run")
class PolySuperFlow {
  @SimpleStepFunction
  static Transition run(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PolySuperFlow.class)
class PolyValidSubFlow extends PolySuperFlow {
  @SimpleStepFunction
  static Transition run(@StepRef Transition step2) {
    return step2;
  }

  @SimpleStepFunction
  static Transition step2(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PolySuperFlow.class)
class PolyCyclicStepSubFlow extends PolySuperFlow {
  @SimpleStepFunction
  static Transition run(@StepRef Transition run, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PolySuperFlow.class)
class PolyRecursiveSubFlow extends PolySuperFlow {
  @SimpleStepFunction
  static Transition run(
      @FlowFactory FlowFactoryPrm<PolyCallerAcyclicFlow> callerFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "invokePoly", acyclic = true)
class PolyCallerAcyclicFlow {
  @SimpleStepFunction
  static Transition invokePoly(
      @FlowFactory FlowFactoryPrm<PolySuperFlow> polyFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PolySuperFlow.class, acyclic = true)
class AcyclicSubFlowCallingOwnSuperFlow extends PolySuperFlow {
  @SimpleStepFunction
  static Transition run(
      @FlowFactory FlowFactoryPrm<PolySuperFlow> superFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class ParameterizedDagChildFlow<T> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callGen", acyclic = true)
class AcyclicCallingParameterizedChildFlow {
  @SimpleStepFunction
  static Transition callGen(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<String>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class ParameterizedCyclicChildFlow<T> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callGen", acyclic = true)
class AcyclicCallingParameterizedCyclicChildFlow {
  @SimpleStepFunction
  static Transition callGen(
      @FlowFactory FlowFactoryPrm<ParameterizedCyclicChildFlow<String>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicIntegerGenericChildFlow extends ParameterizedDagChildFlow<Integer> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicStringGenericChildFlow extends ParameterizedDagChildFlow<String> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicOpenGenericChildFlow<U> extends ParameterizedDagChildFlow<U> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicNumberBoundedGenericChildFlow<U extends Number> extends ParameterizedDagChildFlow<U> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callWildcard", acyclic = true)
class AcyclicCallingWildcardNumberChildFlow {
  @SimpleStepFunction
  static Transition callWildcard(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<? extends Number>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class PairGenericBaseFlow<A, B> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PairGenericBaseFlow.class)
class CyclicDiagonalPairChildFlow<U> extends PairGenericBaseFlow<U, U> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callPair", acyclic = true)
class AcyclicCallingDistinctPairFlow {
  @SimpleStepFunction
  static Transition callPair(
      @FlowFactory FlowFactoryPrm<PairGenericBaseFlow<String, Integer>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callPair", acyclic = true)
class AcyclicCallingMatchingPairFlow {
  @SimpleStepFunction
  static Transition callPair(
      @FlowFactory FlowFactoryPrm<PairGenericBaseFlow<String, String>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callGen")
class GenericCallerBaseFlow<X> {
  @SimpleStepFunction
  static <X> Transition callGen(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<X>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = GenericCallerBaseFlow.class, acyclic = true)
class StringSpecializedCallerFlow extends GenericCallerBaseFlow<String> {}

@FlowType(firstStep = "forward")
class MidGenericForwardingFlow<T> {
  @SimpleStepFunction
  static <T> Transition forward(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<T>> leafFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "start", acyclic = true)
class AAcyclicStringForwardingRootFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<MidGenericForwardingFlow<String>> midFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "start", acyclic = true)
class ZAcyclicIntegerForwardingRootFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<MidGenericForwardingFlow<Integer>> midFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "expand", acyclic = true)
class InfiniteExpandingGenericFlow<T> {
  @SimpleStepFunction
  static <T> Transition expand(
      @FlowFactory FlowFactoryPrm<InfiniteExpandingGenericFlow<java.util.List<T>>> nextFactory,
      @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicRawGenericChildFlow extends ParameterizedDagChildFlow {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callAny", acyclic = true)
class AcyclicCallingUnboundedWildcardChildFlow {
  @SimpleStepFunction
  static Transition callAny(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<?>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(firstStep = "callRaw", acyclic = true)
class AcyclicCallingRawTargetChildFlow {
  @SimpleStepFunction
  static Transition callRaw(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(extendz = PairGenericBaseFlow.class)
class CyclicRawPairChildFlow extends PairGenericBaseFlow {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callPair", acyclic = true)
class AcyclicCallingUnboundedPairWildcardFlow {
  @SimpleStepFunction
  static Transition callPair(
      @FlowFactory FlowFactoryPrm<PairGenericBaseFlow<?, ?>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class BoundedNumberBaseFlow<T extends Number> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(extendz = BoundedNumberBaseFlow.class)
class CyclicRawBoundedChildFlow extends BoundedNumberBaseFlow {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callWild", acyclic = true)
class AcyclicCallingBoundedBaseUnboundedWildFlow {
  @SimpleStepFunction
  static Transition callWild(
      @FlowFactory FlowFactoryPrm<BoundedNumberBaseFlow<?>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callWild", acyclic = true)
class AcyclicCallingBoundedBaseExplicitWildFlow {
  @SimpleStepFunction
  static Transition callWild(
      @FlowFactory FlowFactoryPrm<BoundedNumberBaseFlow<? extends Number>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicIntListChildFlow extends ParameterizedDagChildFlow<java.util.List<Integer>> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicStringListChildFlow extends ParameterizedDagChildFlow<java.util.List<String>> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicWildNumberListChildFlow
    extends ParameterizedDagChildFlow<java.util.List<? extends Number>> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicWildIntListChildFlow
    extends ParameterizedDagChildFlow<java.util.List<? extends Integer>> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicWildOpenListChildFlow<U>
    extends ParameterizedDagChildFlow<java.util.List<? extends U>> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class CyclicPlainOpenListChildFlow<U> extends ParameterizedDagChildFlow<java.util.List<U>> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callNested", acyclic = true)
class AcyclicCallingInvariantNestedWildListFlow {
  @SimpleStepFunction
  static Transition callNested(
      @FlowFactory
          FlowFactoryPrm<ParameterizedDagChildFlow<java.util.List<? extends Number>>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "callNested", acyclic = true)
class AcyclicCallingOuterWildNestedWildListFlow {
  @SimpleStepFunction
  static Transition callNested(
      @FlowFactory
          FlowFactoryPrm<
                  ParameterizedDagChildFlow<? extends java.util.List<? extends Number>>>
              childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "forward")
class MidNestedListForwardingFlow<T> {
  @SimpleStepFunction
  static <T> Transition forward(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<java.util.List<T>>> leafFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "start", acyclic = true)
class AcyclicWildcardForwardingNestedListRootFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<MidNestedListForwardingFlow<? extends Number>> midFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class PairDagBaseFlow<A, B> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class TripleDagBaseFlow<A, B, C> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class QuadDagBaseFlow<A, B, C, D> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = TripleDagBaseFlow.class)
class CyclicDiagonalTripleFlow<U> extends TripleDagBaseFlow<U, U, U> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = QuadDagBaseFlow.class)
class CyclicPairDiagonalQuadFlow<U, V> extends QuadDagBaseFlow<U, U, V, V> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingRecursiveTripleFlow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<TripleDagBaseFlow<T, java.util.List<T>, T>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingReverseRecursiveTripleFlow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<TripleDagBaseFlow<java.util.List<T>, T, T>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingIndirectRecursiveQuadFlow<T, W> {
  @SimpleStepFunction
  static <T, W> Transition s(
      @FlowFactory
          FlowFactoryPrm<QuadDagBaseFlow<T, java.util.List<W>, W, java.util.Set<T>>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingWildcardAndArrayRecursiveTripleFlow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory
          FlowFactoryPrm<TripleDagBaseFlow<T, java.util.List<? extends T>, T>> wildChildFactory,
      @FlowFactory FlowFactoryPrm<TripleDagBaseFlow<T, T[], T>> arrayChildFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingCompatibleDiagonalTripleFlow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<TripleDagBaseFlow<T, T, T>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "hop")
class TwoHopExpandingMidFlow<X> {
  @SimpleStepFunction
  static <X> Transition hop(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<java.util.List<X>>> backFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class, acyclic = true)
class TwoHopExpandingRootFlow<T> extends ParameterizedDagChildFlow<T> {
  @SimpleStepFunction
  static <T> Transition s1(
      @FlowFactory FlowFactoryPrm<TwoHopExpandingMidFlow<T>> midFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PairDagBaseFlow.class)
class CyclicDiagonalPairFlow<U> extends PairDagBaseFlow<U, U> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PairDagBaseFlow.class)
class CyclicStringCharSeqPairFlow<U extends String> extends PairDagBaseFlow<U, CharSequence> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PairDagBaseFlow.class)
class CyclicIntCharSeqPairFlow<U extends Integer> extends PairDagBaseFlow<U, CharSequence> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingDisjointWildcardPairFlows {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<? extends Number, String>> upperThenConcrete,
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<String, ? extends Number>> concreteThenUpper,
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<? super Integer, String>> lowerThenConcrete,
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<String, ? super Integer>> concreteThenLower,
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<? super String, ? extends Number>> lowerThenUpper,
      @FlowFactory
          FlowFactoryPrm<PairDagBaseFlow<? extends Number, ? extends String>> disjointClassUppers,
      @FlowFactory
          FlowFactoryPrm<
                  PairDagBaseFlow<
                      ? extends java.util.List<Integer>, ? extends java.util.Set<String>>>
              disjointGenericIfaceUppers,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingCompatibleUpperPairFlow {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<? extends Number, Integer>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingCompatibleLowerPairFlow {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<? super Integer, Number>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class AcyclicCallingVarUpperPairFlow<V> {
  @SimpleStepFunction
  static <V> Transition s(
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<? extends V, V>> childFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s1")
class LeafDagBaseFlow<T> {
  @SimpleStepFunction
  static Transition s1(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = LeafDagBaseFlow.class)
class CyclicStringLeafFlow extends LeafDagBaseFlow<String> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = LeafDagBaseFlow.class)
class CyclicIntegerLeafFlow extends LeafDagBaseFlow<Integer> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = LeafDagBaseFlow.class)
class CyclicDoubleLeafFlow extends LeafDagBaseFlow<Double> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = LeafDagBaseFlow.class)
class CyclicNumberLeafFlow extends LeafDagBaseFlow<Number> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class MidConstrainedForwardingFlow<U> extends ParameterizedDagChildFlow<U> {
  @SimpleStepFunction
  static <U> Transition s1(
      @FlowFactory FlowFactoryPrm<LeafDagBaseFlow<U>> leafFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class MidDiagonalForwardingFlow<U> extends ParameterizedDagChildFlow<U> {
  @SimpleStepFunction
  static <U> Transition s1(
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<U, String>> pairFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = PairDagBaseFlow.class)
class CyclicMixedNumberPairFlow extends PairDagBaseFlow<Integer, Double> {
  @SimpleStepFunction
  static Transition s1(@StepRef Transition s1, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = ParameterizedDagChildFlow.class)
class MidSameVarPairForwardingFlow<U> extends ParameterizedDagChildFlow<U> {
  @SimpleStepFunction
  static <U> Transition s1(
      @FlowFactory FlowFactoryPrm<PairDagBaseFlow<U, U>> pairFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "start", acyclic = true)
class AcyclicWildcardForwardingUpperRootFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<? extends Number>> midFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "start", acyclic = true)
class AcyclicWildcardForwardingLowerRootFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<ParameterizedDagChildFlow<? super Integer>> midFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s", acyclic = true)
class WildDagRootFlow {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL01Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL01Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL01Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL02Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL02Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL02Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL03Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL03Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL03Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL04Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL04Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL04Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL05Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL05Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL05Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL06Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL06Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL06Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL07Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL07Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL07Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL08Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL08Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL08Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL09Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL09Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL09Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL10Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL10Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL10Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL11Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL11Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL11Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL12Flow<?>> left,
      @FlowFactory FlowFactoryPrm<WildDagL12Flow<?>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL12Flow<T> {
  @SimpleStepFunction
  static Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL13Flow<? extends Number>> left,
      @FlowFactory FlowFactoryPrm<WildDagL13Flow<? extends Number>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL13Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL14Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL15Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL14Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL14Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL15Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL16Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL15Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL15Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL16Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL17Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL16Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL16Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL17Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL18Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL17Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL17Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL18Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL19Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL18Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL18Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL19Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL20Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL19Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL19Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL20Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL21Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL20Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL20Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL21Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL22Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL21Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL21Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL22Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL23Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL22Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL22Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL23Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL24Flow<? extends T>> shortcut,
      @FlowFactory FlowFactoryPrm<WildDagL23Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL23Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<WildDagL24Flow<? extends T>> left,
      @FlowFactory FlowFactoryPrm<WildDagL24Flow<? extends T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "s")
class WildDagL24Flow<T> {
  @SimpleStepFunction
  static <T> Transition s(
      @FlowFactory FlowFactoryPrm<LeafDagBaseFlow<T>> left,
      @FlowFactory FlowFactoryPrm<LeafDagBaseFlow<T>> right,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "done")
class MemoDispatchBaseFlow<T> {
  @SimpleStepFunction
  static Transition done(@Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = MemoDispatchBaseFlow.class)
class MemoSafeStringDispatchFlow extends MemoDispatchBaseFlow<String> {}

@FlowType(extendz = MemoDispatchBaseFlow.class)
class MemoSafeIntegerDispatchFlow extends MemoDispatchBaseFlow<Integer> {}

@FlowType(extendz = MemoDispatchBaseFlow.class)
class MemoLoopIntegerDispatchFlow extends MemoDispatchBaseFlow<Integer> {
  @SimpleStepFunction
  static Transition done(
      @FlowFactory FlowFactoryPrm<MemoBridgeFlow> bridgeFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "dispatch")
class MemoGenericHubFlow<T> {
  @SimpleStepFunction
  static <T> Transition dispatch(
      @FlowFactory FlowFactoryPrm<MemoDispatchBaseFlow<T>> dispatchFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "toHub")
class MemoBridgeFlow {
  @SimpleStepFunction
  static Transition toHub(
      @FlowFactory FlowFactoryPrm<MemoGenericHubFlow<String>> hubFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "step1", acyclic = true)
class MemoCycleRootBridgeFirstFlow {
  @SimpleStepFunction
  static Transition step1(
      @FlowFactory FlowFactoryPrm<MemoBridgeFlow> bridgeFactory, @StepRef Transition step2) {
    return step2;
  }

  @SimpleStepFunction
  static Transition step2(
      @FlowFactory FlowFactoryPrm<MemoGenericHubFlow<Integer>> intHubFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "run", acyclic = true)
class AMemoBridgeOnlyRootFlow {
  @SimpleStepFunction
  static Transition run(
      @FlowFactory FlowFactoryPrm<MemoBridgeFlow> bridgeFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "run", acyclic = true)
class ZMemoIntegerRootFlow {
  @SimpleStepFunction
  static Transition run(
      @FlowFactory FlowFactoryPrm<MemoGenericHubFlow<Integer>> intHubFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "run")
class RawCallerConcreteFactoryParentFlow<T> {
  @SimpleStepFunction
  static Transition run(
      @FlowFactory FlowFactoryPrm<LeafDagBaseFlow<String>> leafFactory, @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(extendz = RawCallerConcreteFactoryParentFlow.class)
class RawSubOfConcreteFactoryParentFlow extends RawCallerConcreteFactoryParentFlow {}

@FlowType(firstStep = "start", acyclic = true)
class AcyclicCallingWildcardConcreteParentFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<RawCallerConcreteFactoryParentFlow<?>> parentFactory,
      @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(firstStep = "start", acyclic = true)
class AcyclicCallingExplicitRawConcreteParentFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<RawCallerConcreteFactoryParentFlow> parentFactory,
      @Terminal Transition end) {
    return end;
  }
}

@FlowType(firstStep = "run")
class RawEraseGenericParentFlow<T extends Number> {
  @SimpleStepFunction
  static <T extends Number> Transition run(
      @FlowFactory FlowFactoryPrm<LeafDagBaseFlow<T>> leafFactory, @Terminal Transition end) {
    return end;
  }
}

@FlowType(extendz = RawEraseGenericParentFlow.class, acyclic = true)
class TypedIntegerEraseSubFlow extends RawEraseGenericParentFlow<Integer> {}

@SuppressWarnings("rawtypes")
@FlowType(extendz = RawEraseGenericParentFlow.class)
class RawEraseSubFlow extends RawEraseGenericParentFlow {}

@FlowType(firstStep = "start", acyclic = true)
class AcyclicCallingWildcardRawParentFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<RawEraseGenericParentFlow<?>> parentFactory,
      @Terminal Transition end) {
    return end;
  }
}

@SuppressWarnings("rawtypes")
@FlowType(firstStep = "start", acyclic = true)
class AcyclicCallingExplicitRawParentFlow {
  @SimpleStepFunction
  static Transition start(
      @FlowFactory FlowFactoryPrm<RawEraseGenericParentFlow> parentFactory,
      @Terminal Transition end) {
    return end;
  }
}

