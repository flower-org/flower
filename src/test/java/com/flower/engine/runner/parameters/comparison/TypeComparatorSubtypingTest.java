package com.flower.engine.runner.parameters.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.engine.runner.parameters.comparison.context.GenericComparisonContext;
import com.flower.engine.runner.parameters.comparison.context.GlobalFunctionAssumedType;
import com.flower.engine.runner.parameters.comparison.context.MaterializedTypesContext;
import java.io.Serializable;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.apache.commons.lang3.reflect.TypeUtils;
import org.junit.jupiter.api.Test;

/** Java subtyping TypeComparator must accept: non-generic subclasses of parameterized types, wildcards, arrays. */
public class TypeComparatorSubtypingTest {
  interface Pollable<T> {}

  static class Prices implements Pollable<BigDecimal> {}

  static class Clock implements Supplier<Instant> {
    @Override
    public Instant get() {
      return Instant.EPOCH;
    }
  }

  static class StringList extends ArrayList<String> {}

  /** Reaches Pollable only through a raw type, which erases its arguments. */
  @SuppressWarnings("rawtypes")
  static class RawPrices implements Pollable {}

  static class Order {}

  static class Base {}

  static class Sub extends Base {}

  @SuppressWarnings("unused")
  static class Fields {
    Pollable<BigDecimal> pollableBigDecimal;
    Pollable<String> pollableString;
    Supplier<Instant> supplierInstant;
    List<String> listString;
    List<Integer> listInteger;
    Class<Sub> classSub;
    Class<?> classAny;
    Predicate<Object> predicateObject;
    Predicate<Sub> predicateSub;
    Predicate<? super Order> predicateSuperOrder;
    List<Sub> listSub;
    List<Base> listBase;
    List<? extends Base> listExtendsBase;
    List<? extends Sub> listExtendsSub;
    List<? super Sub> listSuperSub;
    List<? super Base> listSuperBase;
    List<String>[] arrayOfListString;
    String[] stringArray;
    int[] intArray;
    Comparable<String>[] arrayOfComparableString;
    Comparable<Integer>[] arrayOfComparableInteger;
    List<?>[] arrayOfListAny;
  }

  static Type type(String field) throws NoSuchFieldException {
    return Fields.class.getDeclaredField(field).getGenericType();
  }

  static boolean assignable(Type from, Type to) {
    return TypeComparator.isTypeAssignable1(from, to, MaterializedTypesContext.INSTANCE);
  }

  static boolean assignable(String from, String to) throws NoSuchFieldException {
    return assignable(type(from), type(to));
  }

  @Test
  void nonGenericSubclass_toParameterizedSupertype() throws Exception {
    assertTrue(assignable(Prices.class, type("pollableBigDecimal")));
    assertFalse(assignable(Prices.class, type("pollableString")));
    assertTrue(assignable(Clock.class, type("supplierInstant")));
    assertTrue(assignable(StringList.class, type("listString")));
    assertFalse(assignable(StringList.class, type("listInteger")));
  }

  @Test
  void rawTypes_stillNotAssignableToParameterized() throws Exception {
    assertFalse(assignable(List.class, type("listString")));
    assertFalse(assignable(RawPrices.class, type("pollableBigDecimal")));
  }

  @Test
  void wildcards() throws Exception {
    assertTrue(assignable("classSub", "classAny"));
    assertTrue(assignable("predicateObject", "predicateSuperOrder"));
    assertFalse(assignable("predicateSub", "predicateSuperOrder"));
    assertTrue(assignable("listSub", "listExtendsBase"));
    assertTrue(assignable("listExtendsSub", "listExtendsBase"));
    assertFalse(assignable("listExtendsBase", "listExtendsSub"));
    assertTrue(assignable("listSuperBase", "listSuperSub"));
    assertFalse(assignable("listSuperSub", "listSuperBase"));
    assertFalse(assignable("listSuperSub", "listSub"));
    assertTrue(assignable("listExtendsSub", "listSub"));
  }

  /** Assumes "T" is any type it's compared to, except String; records each assumption. */
  static class RecordingContext implements GenericComparisonContext {
    final List<GlobalFunctionAssumedType> assumed = new ArrayList<>();

    @Override
    public boolean isAssignableVariable(TypeVariable from, TypeVariable to) {
      return false;
    }

    @Override
    public boolean isAssignableFromVariableToMaterialized(TypeVariable from, Type to) {
      assumed.add(new GlobalFunctionAssumedType(from.getName(), to));
      return !to.equals(String.class);
    }

    @Override
    public boolean isAssignableMaterializedToVariable(Type from, TypeVariable to) {
      assumed.add(new GlobalFunctionAssumedType(to.getName(), from));
      return true;
    }

    @Override
    public List<GlobalFunctionAssumedType> getAssumedTypes() {
      return assumed;
    }

    @Override
    public void dropAssumedTypesSince(int mark) {
      assumed.subList(mark, assumed.size()).clear();
    }
  }

  @SuppressWarnings("unused")
  static class Generic<T> {
    T value;
    T[] array;
  }

  static TypeVariable<?> typeVariableT() {
    return Generic.class.getTypeParameters()[0];
  }

  @Test
  void typeVariable_toLowerBoundedWildcard_notAssignable() {
    RecordingContext context = new RecordingContext();
    // T may be any type, e.g. Integer, so it's not known to be a supertype of String
    Type superString = TypeUtils.wildcardType().withLowerBounds(String.class).build();
    assertFalse(TypeComparator.isTypeAssignable1(typeVariableT(), superString, context));
    // Lower bounds with type variables are compared the other way round, which directional contexts can't do
    Type superT = TypeUtils.wildcardType().withLowerBounds(typeVariableT()).build();
    assertFalse(TypeComparator.isTypeAssignable1(Object.class, superT, context));
    assertTrue(context.assumed.isEmpty());
  }

  @Test
  void typeVariable_toUpperBoundedWildcard_usesContext() {
    RecordingContext context = new RecordingContext();
    Type extendsNumber = TypeUtils.wildcardType().withUpperBounds(Number.class).build();
    assertTrue(TypeComparator.isTypeAssignable1(typeVariableT(), extendsNumber, context));
    assertEquals(1, context.assumed.size());
  }

  @Test
  void failedWildcardComparison_dropsItsAssumptions() {
    RecordingContext context = new RecordingContext();
    // T fits Number (assumed), then fails String: the Number assumption must be dropped
    Type extendsNumberAndString = TypeUtils.wildcardType().withUpperBounds(Number.class, String.class).build();
    assertFalse(TypeComparator.isTypeAssignable1(typeVariableT(), extendsNumberAndString, context));
    assertTrue(context.assumed.isEmpty());
  }

  static class Outer<T> {
    class Inner {}
  }

  @SuppressWarnings("unused")
  static class HoldsInner<T> {
    Outer<T>.Inner inner;
  }

  @Test
  void substitutedInnerClassWithoutOwnTypeArguments_printable() throws Exception {
    // Outer<T>.Inner has no type arguments of its own: substituting T used to build a type whose toString() threw
    // (commons-lang3 LANG-1645), e.g. while formatting a wiring error
    Type innerOfT = HoldsInner.class.getDeclaredField("inner").getGenericType();
    Type innerOfString = ParameterizedTypeComparator.substitute(innerOfT, variable -> String.class);
    assertTrue(innerOfString.getTypeName().contains("Outer<java.lang.String>"), innerOfString.getTypeName());
    assertTrue(innerOfString.toString().contains("Inner"), innerOfString.toString());
  }

  @Test
  void genericArray_toPrimitiveArray_notAssignable() throws Exception {
    // The context would accept T as int, but a T[] is never an int[]
    RecordingContext context = new RecordingContext();
    Type arrayOfT = Generic.class.getDeclaredField("array").getGenericType();
    assertFalse(TypeComparator.isTypeAssignable1(arrayOfT, int[].class, context));
    assertTrue(TypeComparator.isTypeAssignable1(arrayOfT, Integer[].class, context));
  }

  @Test
  void genericArrays() throws Exception {
    assertTrue(assignable(type("arrayOfListString"), Serializable.class));
    assertTrue(assignable(type("arrayOfListString"), Cloneable.class));
    assertTrue(assignable(type("arrayOfListString"), Object.class));
    assertTrue(assignable(type("arrayOfListString"), Object[].class));
    assertFalse(assignable(type("arrayOfListString"), String.class));
    assertFalse(assignable(type("arrayOfListString"), String[].class));
    assertTrue(assignable("arrayOfListString", "arrayOfListAny"));
    assertTrue(assignable("stringArray", "arrayOfComparableString"));
    assertFalse(assignable("stringArray", "arrayOfComparableInteger"));
    assertFalse(assignable("intArray", "arrayOfComparableInteger"));
  }
}
