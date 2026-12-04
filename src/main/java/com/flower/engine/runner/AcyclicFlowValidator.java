package com.flower.engine.runner;

import com.flower.conf.FactoryOfFlowTypeFactories;
import com.flower.engine.runner.step.InternalTransition;
import com.flower.engine.runner.step.StepCallContext;
import com.google.common.base.Preconditions;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

final class AcyclicFlowValidator {
  private enum VisitState {
    VISITING,
    VERIFIED_ACYCLIC
  }

  private static final class CandidateTarget {
    final FlowCallContext flow;
    final Type specializedFlowType;

    CandidateTarget(FlowCallContext flow, Type specializedFlowType) {
      this.flow = flow;
      this.specializedFlowType = specializedFlowType;
    }
  }

  private static final class StepFactoryRef {
    final String stepName;
    final FactoryOfFlowTypeFactories<?> factory;

    StepFactoryRef(String stepName, FactoryOfFlowTypeFactories<?> factory) {
      this.stepName = stepName;
      this.factory = factory;
    }
  }

  private static final class FlowCallHop {
    final FlowCallContext caller;
    final String stepName;
    final FlowCallContext declaredTarget;
    final FlowCallContext actualTarget;

    FlowCallHop(
        FlowCallContext caller,
        String stepName,
        FlowCallContext declaredTarget,
        FlowCallContext actualTarget) {
      this.caller = caller;
      this.stepName = stepName;
      this.declaredTarget = declaredTarget;
      this.actualTarget = actualTarget;
    }
  }

  private AcyclicFlowValidator() {}

  static void validate(Map<Class<?>, FlowCallContext> flowsByClass) {
    boolean hasAcyclic = false;
    for (FlowCallContext flow : flowsByClass.values()) {
      if (flow.acyclic) {
        hasAcyclic = true;
        break;
      }
    }
    if (!hasAcyclic) {
      return;
    }

    List<FlowCallContext> allFlows = new ArrayList<>(flowsByClass.values());
    allFlows.sort(
        Comparator.comparing(
                (FlowCallContext flow) -> flow.flowName,
                Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(flow -> flow.flowType.getName()));

    Set<Class<?>> visitingFlows = new HashSet<>();
    Map<String, Set<Class<?>>> verifiedReachableClassesByKey = new HashMap<>();
    for (FlowCallContext flow : allFlows) {
      if (flow.acyclic) {
        validateFlow(
            flow,
            flow,
            GenericSubtypeMatcher.selfType(flow.flowType),
            new ArrayDeque<>(),
            visitingFlows,
            verifiedReachableClassesByKey,
            flowsByClass,
            allFlows);
      }
    }
  }

  private static Set<Class<?>> validateFlow(
      FlowCallContext rootAcyclicFlow,
      FlowCallContext currentFlow,
      Type currentFlowGenericType,
      Deque<FlowCallHop> callChain,
      Set<Class<?>> visitingFlows,
      Map<String, Set<Class<?>>> verifiedReachableClassesByKey,
      Map<Class<?>, FlowCallContext> flowsByClass,
      List<FlowCallContext> allFlows) {
    String verificationKey =
        GenericSubtypeMatcher.canonicalSpecializationKey(
            currentFlow.flowType, currentFlowGenericType);
    @Nullable
    Set<Class<?>> cachedReachable = verifiedReachableClassesByKey.get(verificationKey);
    if (cachedReachable != null && Collections.disjoint(visitingFlows, cachedReachable)) {
      return cachedReachable;
    }
    if (!visitingFlows.add(currentFlow.flowType)) {
      throw new IllegalStateException(
          String.format(
              "Acyclic Flow [%s] contains a cycle in the Flow call graph: [%s]",
              flowDisplayName(rootAcyclicFlow), formatCallChain(callChain)));
    }

    Set<Class<?>> reachableClasses = new HashSet<>();
    reachableClasses.add(currentFlow.flowType);
    try {
      List<StepFactoryRef> reachableFactories =
          validateReachableStepsAndCollectFactories(rootAcyclicFlow, currentFlow, callChain);

      for (StepFactoryRef ref : reachableFactories) {
        if (ref.factory.isDynamic()) {
          if (callChain.isEmpty()) {
            throw new IllegalStateException(
                String.format(
                    "Flow [%s] is marked acyclic, but Step [%s] parameter [%s] uses dynamic @FlowFactory, which is not provably acyclic",
                    flowDisplayName(currentFlow),
                    ref.stepName,
                    ref.factory.getFunctionParameterName()));
          } else {
            throw new IllegalStateException(
                String.format(
                    "Acyclic Flow [%s] calls Flow [%s] (call chain: [%s]), whose Step [%s] parameter [%s] uses dynamic @FlowFactory, which is not provably acyclic",
                    flowDisplayName(rootAcyclicFlow),
                    flowDisplayName(currentFlow),
                    formatCallChain(callChain),
                    ref.stepName,
                    ref.factory.getFunctionParameterName()));
          }
        }

        Class<?> targetClass = Preconditions.checkNotNull(ref.factory.getTargetFlowType());
        FlowCallContext declaredTarget = Preconditions.checkNotNull(flowsByClass.get(targetClass));
        Type declaredTargetType =
            GenericSubtypeMatcher.matchCandidateType(
                currentFlowGenericType, ref.factory, targetClass, targetClass);

        List<CandidateTarget> candidateTargets = new ArrayList<>();
        if (declaredTargetType != null) {
          candidateTargets.add(new CandidateTarget(declaredTarget, declaredTargetType));
        }
        for (FlowCallContext candidate : allFlows) {
          if (!candidate.flowType.equals(targetClass)) {
            Type matchedType =
                GenericSubtypeMatcher.matchCandidateType(
                    currentFlowGenericType, ref.factory, targetClass, candidate.flowType);
            if (matchedType != null) {
              candidateTargets.add(new CandidateTarget(candidate, matchedType));
            }
          }
        }

        for (CandidateTarget candidateTarget : candidateTargets) {
          callChain.addLast(
              new FlowCallHop(currentFlow, ref.stepName, declaredTarget, candidateTarget.flow));
          try {
            Set<Class<?>> childReachable =
                validateFlow(
                    rootAcyclicFlow,
                    candidateTarget.flow,
                    candidateTarget.specializedFlowType,
                    callChain,
                    visitingFlows,
                    verifiedReachableClassesByKey,
                    flowsByClass,
                    allFlows);
            reachableClasses.addAll(childReachable);
          } finally {
            callChain.removeLast();
          }
        }
      }

      Set<Class<?>> immutableReachable = Collections.unmodifiableSet(reachableClasses);
      verifiedReachableClassesByKey.put(verificationKey, immutableReachable);
      return immutableReachable;
    } finally {
      visitingFlows.remove(currentFlow.flowType);
    }
  }

  private static List<StepFactoryRef> validateReachableStepsAndCollectFactories(
      FlowCallContext rootAcyclicFlow,
      FlowCallContext currentFlow,
      Deque<FlowCallHop> callChain) {
    Map<String, VisitState> stepStates = new HashMap<>();
    Deque<String> stepStack = new ArrayDeque<>();
    List<StepFactoryRef> reachableFactories = new ArrayList<>();

    visitStep(
        rootAcyclicFlow,
        currentFlow,
        callChain,
        currentFlow.firstStepName,
        stepStates,
        stepStack,
        reachableFactories);

    return reachableFactories;
  }

  private static void visitStep(
      FlowCallContext rootAcyclicFlow,
      FlowCallContext currentFlow,
      Deque<FlowCallHop> callChain,
      String stepName,
      Map<String, VisitState> stepStates,
      Deque<String> stepStack,
      List<StepFactoryRef> reachableFactories) {
    StepCallContext step = Preconditions.checkNotNull(currentFlow.stepCalls.get(stepName));
    stepStates.put(stepName, VisitState.VISITING);
    stepStack.addLast(stepName);

    for (FactoryOfFlowTypeFactories<?> factory : step.getChildFlowFactories()) {
      reachableFactories.add(new StepFactoryRef(stepName, factory));
    }

    for (InternalTransition transition : step.getTransitions()) {
      String nextStep = transition.getStepName();
      if (transition.isTerminal() || nextStep == null) {
        continue;
      }

      VisitState nextState = stepStates.get(nextStep);
      if (nextState == VisitState.VISITING) {
        String stepCycle = formatStepCycle(stepStack, nextStep);
        if (callChain.isEmpty()) {
          throw new IllegalStateException(
              String.format(
                  "Flow [%s] is marked acyclic, but contains a step cycle: [%s]",
                  flowDisplayName(currentFlow), stepCycle));
        } else {
          throw new IllegalStateException(
              String.format(
                  "Acyclic Flow [%s] calls Flow [%s] (call chain: [%s]), which contains a step cycle: [%s]",
                  flowDisplayName(rootAcyclicFlow),
                  flowDisplayName(currentFlow),
                  formatCallChain(callChain),
                  stepCycle));
        }
      } else if (nextState == null) {
        visitStep(
            rootAcyclicFlow,
            currentFlow,
            callChain,
            nextStep,
            stepStates,
            stepStack,
            reachableFactories);
      }
    }

    stepStack.removeLast();
    stepStates.put(stepName, VisitState.VERIFIED_ACYCLIC);
  }

  private static String flowDisplayName(FlowCallContext flow) {
    String name = flow.flowName;
    return name != null ? name : flow.flowType.getName();
  }

  private static String formatStepCycle(Deque<String> stepStack, String repeatedStep) {
    return String.join(" -> ", stepStack) + " -> " + repeatedStep;
  }

  private static String formatCallChain(Deque<FlowCallHop> callChain) {
    StringBuilder sb = new StringBuilder();
    boolean first = true;
    for (FlowCallHop hop : callChain) {
      if (first) {
        sb.append(flowDisplayName(hop.caller));
        first = false;
      }
      sb.append(" (step ").append(hop.stepName).append(") -> ").append(flowDisplayName(hop.actualTarget));
      if (!hop.actualTarget.flowType.equals(hop.declaredTarget.flowType)) {
        sb.append(" [subtype of ").append(flowDisplayName(hop.declaredTarget)).append("]");
      }
    }
    return sb.toString();
  }
}
