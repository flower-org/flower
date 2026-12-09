package com.flower.engine.runner.parameters.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.reflect.TypeToken;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Hierarchy walking of ParameterizedTypeComparator; argument comparison is covered by TypeComparatorTest. */
public class ParameterizedTypeComparatorTest {
  interface I<A> {}

  interface SubI<Y> extends I<Y> {}

  @SuppressWarnings("rawtypes")
  static class RawMid implements SubI {}

  static class Leaf<Z> extends RawMid {}

  static class GenericMid<U> implements I<String> {}

  @SuppressWarnings("rawtypes")
  static class RawLeaf<Z> extends GenericMid {}

  static class Plain implements I<String> {}

  static class PlainLeaf<Z> extends Plain {}

  static class Wrapping<W> implements SubI<List<W>> {}

  static class Box<T> {
    SubBox<T> sub;
  }

  static class SubBox<X> extends Box<X> {
    SubBox<X> self;
  }

  static class Two<A, B> {}

  static class Owner<T> {
    class Member implements I<T> {}
  }

  @SuppressWarnings("rawtypes")
  static class MemberLeaf<X> extends Owner.Member {
    MemberLeaf(Owner owner) {
      owner.super();
    }
  }

  static class Outer<T> {
    class Inner<U> extends Two<T, U> {}

    Outer<String>.Inner<T> value;
  }

  static ParameterizedType type(TypeToken<?> token) {
    return (ParameterizedType) token.getType();
  }

  static boolean assignable(TypeToken<?> from, TypeToken<?> to) {
    return ParameterizedTypeComparator.isParameterizedTypeAssignable(type(from), type(to), null);
  }

  @Test
  void substitutesThroughGenericHops() {
    Type found = ParameterizedTypeComparator.findSupertype(new TypeToken<Wrapping<Integer>>() {}.getType(), I.class);
    assertEquals(new TypeToken<I<List<Integer>>>() {}.getType(), found);
    assertTrue(assignable(new TypeToken<Wrapping<Integer>>() {}, new TypeToken<I<List<Integer>>>() {}));
  }

  @Test
  void passesThroughNonGenericClasses() {
    assertTrue(assignable(new TypeToken<PlainLeaf<Integer>>() {}, new TypeToken<I<String>>() {}));
    assertFalse(assignable(new TypeToken<PlainLeaf<Integer>>() {}, new TypeToken<I<Integer>>() {}));
  }

  @Test
  void rawGenericSupertypesErase() {
    // Leaf -> RawMid -> raw SubI -> I: erased at raw SubI, so no I<...> (and no unresolved SubI.Y)
    assertNull(ParameterizedTypeComparator.findSupertype(new TypeToken<Leaf<String>>() {}.getType(), I.class));
    assertFalse(assignable(new TypeToken<Leaf<String>>() {}, new TypeToken<I<String>>() {}));
    // RawLeaf -> raw GenericMid -> I<String>: erased at raw GenericMid
    assertFalse(assignable(new TypeToken<RawLeaf<Integer>>() {}, new TypeToken<I<String>>() {}));
  }

  @Test
  void substitutesArgumentsThatAreSupertypeVariables() throws Exception {
    // SubBox<Box.T> -> Box<Box.T>: Guava's TypeToken.resolveType sees X -> T and T -> X as a cycle and drops both
    TypeVariable<?> boxT = Box.class.getTypeParameters()[0];
    Type found = ParameterizedTypeComparator.findSupertype(Box.class.getDeclaredField("sub").getGenericType(), Box.class);
    assertEquals(boxT, ((ParameterizedType) found).getActualTypeArguments()[0]);

    // SubBox<SubBox.X> -> Box<SubBox.X>: a variable mapped to itself
    TypeVariable<?> subBoxX = SubBox.class.getTypeParameters()[0];
    found = ParameterizedTypeComparator.findSupertype(SubBox.class.getDeclaredField("self").getGenericType(), Box.class);
    assertEquals(subBoxX, ((ParameterizedType) found).getActualTypeArguments()[0]);
  }

  @Test
  void ownerArgumentsDontResolveTheTypesOwnArguments() throws Exception {
    // Outer<String>.Inner<Outer.T> -> Two<String, Outer.T>: Outer.T in Inner's argument is not Outer<String>'s T
    Type found = ParameterizedTypeComparator.findSupertype(Outer.class.getDeclaredField("value").getGenericType(), Two.class);
    Type[] arguments = ((ParameterizedType) found).getActualTypeArguments();
    assertEquals(String.class, arguments[0]);
    assertEquals(Outer.class.getTypeParameters()[0], arguments[1]);
  }

  @Test
  void membersOfRawOwnersErase() {
    // MemberLeaf -> raw Owner.Member -> I<Owner.T>: erased at Owner.Member, so no I<...> (and no unresolved T)
    assertNull(ParameterizedTypeComparator.findSupertype(new TypeToken<MemberLeaf<String>>() {}.getType(), I.class));
    assertFalse(assignable(new TypeToken<MemberLeaf<String>>() {}, new TypeToken<I<String>>() {}));
    // Owner.Member itself, raw
    assertNull(ParameterizedTypeComparator.findSupertype(Owner.Member.class, I.class));
    // Owner<String>.Member isn't raw
    assertEquals(
        new TypeToken<I<String>>() {}.getType(),
        ParameterizedTypeComparator.findSupertype(new TypeToken<Owner<String>.Member>() {}.getType(), I.class));
  }

  @Test
  void ownersTypeArgumentsAreCompared() {
    assertTrue(assignable(new TypeToken<Owner<String>.Member>() {}, new TypeToken<Owner<String>.Member>() {}));
    assertFalse(assignable(new TypeToken<Owner<Integer>.Member>() {}, new TypeToken<Owner<String>.Member>() {}));
    assertTrue(
        assignable(new TypeToken<Outer<String>.Inner<Boolean>>() {}, new TypeToken<Outer<String>.Inner<Boolean>>() {}));
    assertFalse(
        assignable(new TypeToken<Outer<Integer>.Inner<Boolean>>() {}, new TypeToken<Outer<String>.Inner<Boolean>>() {}));
    // Covariant, as type arguments are
    assertTrue(
        assignable(new TypeToken<Outer<Integer>.Inner<Boolean>>() {}, new TypeToken<Outer<Number>.Inner<Boolean>>() {}));
  }
}
