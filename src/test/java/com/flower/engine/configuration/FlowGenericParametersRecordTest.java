package com.flower.engine.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.common.reflect.TypeToken;
import java.lang.reflect.Type;
import java.util.List;
import org.junit.jupiter.api.Test;

public class FlowGenericParametersRecordTest {
  static class Base<T> {}

  static class Middle<U> extends Base<String> {}

  static class Bottom<V> extends Middle<Integer> {}

  static class Wrapping<X> extends Base<List<X>> {}

  static class Renaming<Y> extends Base<Y> {}

  static class Unrelated<T> {}

  static class Bounded<U extends Number> extends Base<U> {}

  @SuppressWarnings("rawtypes")
  static class RawChild extends Bounded {}

  static class Fixed extends Base<List<String>> {}

  static class FixedLeaf extends Fixed {}

  static class ArrayMid<U> extends Base<U[]> {}

  static class ArrayLeaf extends ArrayMid<String> {}

  static class GenericArrayLeaf<W> extends ArrayMid<List<W>> {}

  static class Outer<T> {
    class Parent<A> {}

    class Child extends Outer<String>.Parent<T> {}

    class MemberParent extends Base<T> {}
  }

  @SuppressWarnings("rawtypes")
  static class RawOwnerChild extends Outer.MemberParent {
    RawOwnerChild(Outer owner) {
      owner.super();
    }
  }

  /** Records of {@code types}, closest first, each merged with the next as its FlowSuperType. */
  static FlowGenericParametersRecord chain(Class<?>... types) {
    FlowGenericParametersRecord parent = null;
    FlowGenericParametersRecord record = null;
    for (int i = types.length - 1; i >= 0; i--) {
      record = new FlowGenericParametersRecord(types[i]);
      record.mergeWithParentGenericParametersRecord(parent);
      parent = record;
    }
    return record;
  }

  @Test
  void ownTypeVariableIsItself() {
    FlowGenericParametersRecord record = chain(Renaming.class, Base.class);
    assertEquals(Renaming.class.getTypeParameters()[0], record.getCorrespondingType(Renaming.class, "Y"));
  }

  @Test
  void parentTypeVariableBecomesTheChildsOwn() {
    FlowGenericParametersRecord record = chain(Renaming.class, Base.class);
    assertEquals(Renaming.class.getTypeParameters()[0], record.getCorrespondingType(Base.class, "T"));
  }

  @Test
  void concreteArgumentOfAnIntermediateParent() {
    FlowGenericParametersRecord record = chain(Bottom.class, Middle.class, Base.class);
    assertEquals(String.class, record.getCorrespondingType(Base.class, "T"));
    assertEquals(Integer.class, record.getCorrespondingType(Middle.class, "U"));
    assertEquals(Bottom.class.getTypeParameters()[0], record.getCorrespondingType(Bottom.class, "V"));
  }

  @Test
  void nestedArgument() {
    FlowGenericParametersRecord record = chain(Wrapping.class, Base.class);
    Type expected =
        TypeToken.of(Wrapping.class).resolveType(Base.class.getTypeParameters()[0]).getType();
    assertEquals(expected, record.getCorrespondingType(Base.class, "T"));
    assertEquals("java.util.List<X>", record.getCorrespondingType(Base.class, "T").getTypeName());
  }

  @Test
  void unknownFlowOrNameIsNull() {
    FlowGenericParametersRecord record = chain(Renaming.class, Base.class);
    assertNull(record.getCorrespondingType(Unrelated.class, "T"));
    assertNull(record.getCorrespondingType(Base.class, "Nope"));
  }

  @Test
  void aRawParentErases() {
    FlowGenericParametersRecord record = chain(RawChild.class, Bounded.class, Base.class);
    assertEquals(Number.class, record.getCorrespondingType(Base.class, "T"));
    assertEquals(Number.class, record.getCorrespondingType(Bounded.class, "U"));
  }

  @Test
  void aNonGenericParentKeepsTheType() {
    FlowGenericParametersRecord record = chain(FixedLeaf.class, Fixed.class, Base.class);
    assertEquals(
        new TypeToken<List<String>>() {}.getType(), record.getCorrespondingType(Base.class, "T"));
  }

  @Test
  void ownerArgumentsDontResolveTheParentsArguments() {
    // Child extends Outer<String>.Parent<Outer.T>: Parent's A is the enclosing Outer's T, not String
    FlowGenericParametersRecord record = chain(Outer.Child.class, Outer.Parent.class);
    assertEquals(Outer.class.getTypeParameters()[0], record.getCorrespondingType(Outer.Parent.class, "A"));
  }

  @Test
  void arraysOfConcreteComponentsAreArrayClasses() {
    assertEquals(String[].class, chain(ArrayLeaf.class, ArrayMid.class, Base.class).getCorrespondingType(Base.class, "T"));
    // A generic component stays a GenericArrayType
    assertEquals(
        TypeToken.of(GenericArrayLeaf.class).resolveType(Base.class.getTypeParameters()[0]).getType(),
        chain(GenericArrayLeaf.class, ArrayMid.class, Base.class).getCorrespondingType(Base.class, "T"));
  }

  @Test
  void membersOfRawOwnersErase() {
    // RawOwnerChild extends raw Outer.MemberParent: Base's T (Outer's T there) is erased
    FlowGenericParametersRecord record = chain(RawOwnerChild.class, Outer.MemberParent.class, Base.class);
    assertEquals(Object.class, record.getCorrespondingType(Base.class, "T"));
  }
}
