package com.flower.engine.runner.parameters.comparison.context;

import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * A Global Function's type variables provisionally assigned while their bounds are checked, for recursive bounds:
 * checking candidate C for {@code T extends Comparable<T>} checks C against Comparable<T>, which reaches T again. There,
 * T is C: the same candidate holds (coinductively), and another one fails at once, rather than expanding forever (e.g.
 * {@code class Expanding<X> implements Comparable<Expanding<List<X>>>} would check T against Expanding<String>, then
 * Expanding<List<String>>, ...). An assignment lasts only while its bounds are checked, so a failed alternative leaves
 * none behind; whole comparisons still record GlobalFunctionAssumedTypes, which must agree.
 *
 * <p>Each nested check assigns another type variable, and a Global Function has finitely many, so checks terminate.
 */
final class ProvisionalAssignments {
  private final Map<TypeVariable<?>, Type> assigned = new HashMap<>();

  /**
   * @param variable the Global Function's type variable
   * @param candidate the type assigned to it
   * @param boundsHold checks {@code candidate} against {@code variable}'s bounds
   * @return whether {@code candidate} fits {@code variable}
   */
  boolean check(TypeVariable<?> variable, Type candidate, BooleanSupplier boundsHold) {
    Type current = assigned.get(variable);
    if (current != null) return current.equals(candidate);
    assigned.put(variable, candidate);
    try {
      return boundsHold.getAsBoolean();
    } finally {
      assigned.remove(variable);
    }
  }
}
