package com.flower.engine.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.flower.conf.FactoryOfFlowTypeFactories;
import com.flower.conf.FlowFactoryPrm;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import org.junit.jupiter.api.Test;

class GenericSubtypeMatcherMemoizationTest {
  static class BoxFlow<T> {}

  static class PairFlow<A, B> {}

  static class DiagonalPairFlow<U> extends PairFlow<U, U> {}

  static class FBoundedFlow<T extends Comparable<T>> {}

  static class StringBoxFlow extends BoxFlow<String> {}

  static class NumberBoxFlow extends BoxFlow<Number> {}

  @SuppressWarnings("unused")
  static class ForwardingHolder<T> {
    FlowFactoryPrm<BoxFlow<? extends T>> forwardExtends;
    FlowFactoryPrm<BoxFlow<? super T>> forwardSuper;
    FlowFactoryPrm<BoxFlow<T>> forwardExact;
  }

  @SuppressWarnings("unused")
  static class FactoryHolder {
    FlowFactoryPrm<BoxFlow<?>> unboundedWild;
    FlowFactoryPrm<BoxFlow<? extends Number>> upperNumberWild;
    FlowFactoryPrm<BoxFlow<? extends String>> upperStringWild;
    FlowFactoryPrm<BoxFlow<? super Integer>> lowerIntWild;
    FlowFactoryPrm<BoxFlow<Number>> exactNumber;
    FlowFactoryPrm<PairFlow<? extends Number, ? extends Comparable<Integer>>> pairNumThenComp;
    FlowFactoryPrm<PairFlow<? extends Comparable<Integer>, ? extends Number>> pairCompThenNum;
    FlowFactoryPrm<PairFlow<? extends Number, ? extends Number>> pairTwoNumberWilds;
    FlowFactoryPrm<FBoundedFlow<?>> fBoundedWild;
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private static FactoryOfFlowTypeFactories<?> factoryForField(String fieldName)
      throws NoSuchFieldException {
    ParameterizedType paramType =
        (ParameterizedType) FactoryHolder.class.getDeclaredField(fieldName).getGenericType();
    return new FactoryOfFlowTypeFactories(
        "FactoryHolder", "step", fieldName, FactoryHolder.class, null, false, paramType);
  }

  @Test
  void freshCapturesWithEquivalentBoundsProduceIdenticalCanonicalKeys() throws Exception {
    FactoryOfFlowTypeFactories<?> unboundedFactory = factoryForField("unboundedWild");
    Type matchUnbounded1 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, unboundedFactory, BoxFlow.class, BoxFlow.class);
    Type matchUnbounded2 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, unboundedFactory, BoxFlow.class, BoxFlow.class);
    assertNotNull(matchUnbounded1);
    assertNotNull(matchUnbounded2);
    assertNotEquals(matchUnbounded1, matchUnbounded2);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchUnbounded1),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchUnbounded2));
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(
            BoxFlow.class, GenericSubtypeMatcher.selfType(BoxFlow.class)),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchUnbounded1));

    FactoryOfFlowTypeFactories<?> upperNumFactory = factoryForField("upperNumberWild");
    Type matchUpper1 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, upperNumFactory, BoxFlow.class, BoxFlow.class);
    Type matchUpper2 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, upperNumFactory, BoxFlow.class, BoxFlow.class);
    assertNotNull(matchUpper1);
    assertNotNull(matchUpper2);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchUpper1),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchUpper2));

    FactoryOfFlowTypeFactories<?> lowerIntFactory = factoryForField("lowerIntWild");
    Type matchLower1 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, lowerIntFactory, BoxFlow.class, BoxFlow.class);
    Type matchLower2 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, lowerIntFactory, BoxFlow.class, BoxFlow.class);
    assertNotNull(matchLower1);
    assertNotNull(matchLower2);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchLower1),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, matchLower2));

    FactoryOfFlowTypeFactories<?> numThenComp = factoryForField("pairNumThenComp");
    FactoryOfFlowTypeFactories<?> compThenNum = factoryForField("pairCompThenNum");
    Type diagOrder1 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, numThenComp, PairFlow.class, DiagonalPairFlow.class);
    Type diagOrder2 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, compThenNum, PairFlow.class, DiagonalPairFlow.class);
    assertNotNull(diagOrder1);
    assertNotNull(diagOrder2);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(DiagonalPairFlow.class, diagOrder1),
        GenericSubtypeMatcher.canonicalSpecializationKey(DiagonalPairFlow.class, diagOrder2));

    FactoryOfFlowTypeFactories<?> fBoundedFactory = factoryForField("fBoundedWild");
    Type fBounded1 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, fBoundedFactory, FBoundedFlow.class, FBoundedFlow.class);
    Type fBounded2 =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, fBoundedFactory, FBoundedFlow.class, FBoundedFlow.class);
    assertNotNull(fBounded1);
    assertNotNull(fBounded2);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(FBoundedFlow.class, fBounded1),
        GenericSubtypeMatcher.canonicalSpecializationKey(FBoundedFlow.class, fBounded2));
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void distinctBoundsAndVariableSharingProduceDistinctCanonicalKeys() throws Exception {
    Type unbounded =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("unboundedWild"), BoxFlow.class, BoxFlow.class);
    Type upperNumber =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("upperNumberWild"), BoxFlow.class, BoxFlow.class);
    Type upperString =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("upperStringWild"), BoxFlow.class, BoxFlow.class);
    Type lowerInt =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("lowerIntWild"), BoxFlow.class, BoxFlow.class);
    Type exactNumber =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("exactNumber"), BoxFlow.class, BoxFlow.class);

    assertNotNull(unbounded);
    assertNotNull(upperNumber);
    assertNotNull(upperString);
    assertNotNull(lowerInt);
    assertNotNull(exactNumber);

    String kUnbounded = GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, unbounded);
    String kUpperNum = GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, upperNumber);
    String kUpperStr = GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, upperString);
    String kLowerInt = GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, lowerInt);
    String kExactNum = GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, exactNumber);

    assertNotEquals(kUnbounded, kUpperNum);
    assertNotEquals(kUpperNum, kUpperStr);
    assertNotEquals(kUpperNum, kLowerInt);
    assertNotEquals(kUpperNum, kExactNum);
    assertNotEquals(kUnbounded, kLowerInt);

    // Pair<#0, #0> (shared variable) must remain distinct from Pair<#0, #1> (independent captures).
    ParameterizedType boxUpperPt = (ParameterizedType) upperNumber;
    Type sharedCap = boxUpperPt.getActualTypeArguments()[0];
    Type sharedPairTarget =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return new Type[] {sharedCap, sharedCap};
          }

          @Override
          public Type getRawType() {
            return PairFlow.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };
    ParameterizedType sharedFactoryPrm =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return new Type[] {sharedPairTarget};
          }

          @Override
          public Type getRawType() {
            return FlowFactoryPrm.class;
          }

          @Override
          public Type getOwnerType() {
            return null;
          }
        };
    Type sharedPair =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class,
            new FactoryOfFlowTypeFactories(
                "FactoryHolder",
                "step",
                "sharedPair",
                FactoryHolder.class,
                null,
                false,
                sharedFactoryPrm),
            PairFlow.class,
            PairFlow.class);
    Type independentPair =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class,
            factoryForField("pairTwoNumberWilds"),
            PairFlow.class,
            PairFlow.class);
    assertNotNull(sharedPair);
    assertNotNull(independentPair);
    assertNotEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(PairFlow.class, sharedPair),
        GenericSubtypeMatcher.canonicalSpecializationKey(PairFlow.class, independentPair));
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void multiHopWildcardForwardingCollapsesIntermediateCapturesToSameKey() throws Exception {
    ParameterizedType fwdExtendsPrm =
        (ParameterizedType)
            ForwardingHolder.class.getDeclaredField("forwardExtends").getGenericType();
    FactoryOfFlowTypeFactories forwardExtends =
        new FactoryOfFlowTypeFactories(
            "ForwardingHolder",
            "step",
            "forwardExtends",
            ForwardingHolder.class,
            null,
            false,
            fwdExtendsPrm);

    ParameterizedType fwdSuperPrm =
        (ParameterizedType)
            ForwardingHolder.class.getDeclaredField("forwardSuper").getGenericType();
    FactoryOfFlowTypeFactories forwardSuper =
        new FactoryOfFlowTypeFactories(
            "ForwardingHolder",
            "step",
            "forwardSuper",
            ForwardingHolder.class,
            null,
            false,
            fwdSuperPrm);

    ParameterizedType fwdExactPrm =
        (ParameterizedType)
            ForwardingHolder.class.getDeclaredField("forwardExact").getGenericType();
    FactoryOfFlowTypeFactories forwardExact =
        new FactoryOfFlowTypeFactories(
            "ForwardingHolder",
            "step",
            "forwardExact",
            ForwardingHolder.class,
            null,
            false,
            fwdExactPrm);

    // 1. Direct BoxFlow<? extends Number> vs 1-hop and 2-hop ? extends T forwarding.
    Type directUpper =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class,
            factoryForField("upperNumberWild"),
            BoxFlow.class,
            ForwardingHolder.class);
    // Match ForwardingHolder<? extends Number> directly via BoxFlow<? extends Number> equivalent:
    Type hop0Box =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("upperNumberWild"), BoxFlow.class, BoxFlow.class);
    assertNotNull(hop0Box);
    ParameterizedType hop0AsHolder =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return ((ParameterizedType) hop0Box).getActualTypeArguments();
          }

          @Override
          public Type getRawType() {
            return ForwardingHolder.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };
    Type hop1Box =
        GenericSubtypeMatcher.matchCandidateType(
            hop0AsHolder, forwardExtends, BoxFlow.class, BoxFlow.class);
    assertNotNull(hop1Box);
    ParameterizedType hop1AsHolder =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return ((ParameterizedType) hop1Box).getActualTypeArguments();
          }

          @Override
          public Type getRawType() {
            return ForwardingHolder.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };
    Type hop2Box =
        GenericSubtypeMatcher.matchCandidateType(
            hop1AsHolder, forwardExtends, BoxFlow.class, BoxFlow.class);
    assertNotNull(hop2Box);
    assertNull(directUpper);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, hop0Box),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, hop1Box));
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, hop0Box),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, hop2Box));

    // 2. Direct BoxFlow<? super Integer> vs 1-hop and 2-hop ? super T forwarding.
    Type super0Box =
        GenericSubtypeMatcher.matchCandidateType(
            FactoryHolder.class, factoryForField("lowerIntWild"), BoxFlow.class, BoxFlow.class);
    assertNotNull(super0Box);
    ParameterizedType super0AsHolder =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return ((ParameterizedType) super0Box).getActualTypeArguments();
          }

          @Override
          public Type getRawType() {
            return ForwardingHolder.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };
    Type super1Box =
        GenericSubtypeMatcher.matchCandidateType(
            super0AsHolder, forwardSuper, BoxFlow.class, BoxFlow.class);
    assertNotNull(super1Box);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, super0Box),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, super1Box));

    // 3. Mixed (? extends Number) -> (? super T) -> (? super U):
    //    Retains existential lower-bound witness (rejecting StringBoxFlow while accepting
    //    NumberBoxFlow) AND collapses multi-hop ? super chains to the same canonical key.
    Type mixed1Box =
        GenericSubtypeMatcher.matchCandidateType(
            hop0AsHolder, forwardSuper, BoxFlow.class, BoxFlow.class);
    assertNotNull(mixed1Box);
    ParameterizedType mixed1AsHolder =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return ((ParameterizedType) mixed1Box).getActualTypeArguments();
          }

          @Override
          public Type getRawType() {
            return ForwardingHolder.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };
    Type mixed2Box =
        GenericSubtypeMatcher.matchCandidateType(
            mixed1AsHolder, forwardSuper, BoxFlow.class, BoxFlow.class);
    assertNotNull(mixed2Box);
    assertEquals(
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, mixed1Box),
        GenericSubtypeMatcher.canonicalSpecializationKey(BoxFlow.class, mixed2Box));

    ParameterizedType mixed2AsHolder =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return ((ParameterizedType) mixed2Box).getActualTypeArguments();
          }

          @Override
          public Type getRawType() {
            return ForwardingHolder.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };
    assertNull(
        GenericSubtypeMatcher.matchCandidateType(
            mixed2AsHolder, forwardExact, BoxFlow.class, StringBoxFlow.class));
    assertNotNull(
        GenericSubtypeMatcher.matchCandidateType(
            mixed2AsHolder, forwardExact, BoxFlow.class, NumberBoxFlow.class));
  }

  @SuppressWarnings("unused")
  static class GlobalMethodSamples {
    static <T> void unboundedGlobal(FlowFactoryPrm<BoxFlow<T>> factory) {}

    static <T extends Number> void numberBoundedGlobal(FlowFactoryPrm<BoxFlow<T>> factory) {}
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  void unscopedMethodTypeVariableDoesNotHijackCallerTypeArgAndPreservesBounds() throws Exception {
    ParameterizedType callerStringBox =
        new ParameterizedType() {
          @Override
          public Type[] getActualTypeArguments() {
            return new Type[] {String.class};
          }

          @Override
          public Type getRawType() {
            return BoxFlow.class;
          }

          @Override
          public Type getOwnerType() {
            return GenericSubtypeMatcherMemoizationTest.class;
          }
        };

    ParameterizedType unboundedGlobalPrm =
        (ParameterizedType)
            GlobalMethodSamples.class
                .getDeclaredMethod("unboundedGlobal", FlowFactoryPrm.class)
                .getGenericParameterTypes()[0];
    FactoryOfFlowTypeFactories unscopedUnbounded =
        new FactoryOfFlowTypeFactories(
            "BoxFlow", "unboundedGlobal", "factory", null, null, false, unboundedGlobalPrm);

    // Caller is BoxFlow<String> (T=String), but declaringFlowType is null (global method <T>),
    // so NumberBoxFlow must still match rather than having caller's T=String substituted.
    assertNotNull(
        GenericSubtypeMatcher.matchCandidateType(
            callerStringBox, unscopedUnbounded, BoxFlow.class, NumberBoxFlow.class));
    assertNotNull(
        GenericSubtypeMatcher.matchCandidateType(
            callerStringBox, unscopedUnbounded, BoxFlow.class, StringBoxFlow.class));

    ParameterizedType boundedGlobalPrm =
        (ParameterizedType)
            GlobalMethodSamples.class
                .getDeclaredMethod("numberBoundedGlobal", FlowFactoryPrm.class)
                .getGenericParameterTypes()[0];
    FactoryOfFlowTypeFactories unscopedBounded =
        new FactoryOfFlowTypeFactories(
            "BoxFlow", "numberBoundedGlobal", "factory", null, null, false, boundedGlobalPrm);

    assertNotNull(
        GenericSubtypeMatcher.matchCandidateType(
            callerStringBox, unscopedBounded, BoxFlow.class, NumberBoxFlow.class));
    assertNull(
        GenericSubtypeMatcher.matchCandidateType(
            callerStringBox, unscopedBounded, BoxFlow.class, StringBoxFlow.class));
  }
}
