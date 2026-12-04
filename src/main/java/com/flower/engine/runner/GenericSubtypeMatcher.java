package com.flower.engine.runner;

import com.flower.conf.FactoryOfFlowTypeFactories;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Array;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Checks whether a registered Flow class can type-safely be passed as an argument to a non-dynamic
 * {@code @FlowFactory} parameter {@code FlowFactoryPrm<T>}, accounting for generic type arguments,
 * wildcards, type-variable bounds, and generic Flow inheritance.
 */
final class GenericSubtypeMatcher {
  private static final Type[] EMPTY_TYPES = new Type[0];
  private static final Type[] OBJECT_BOUND = new Type[] {Object.class};
  private static final int MAX_RECURSION_DEPTH = 48;

  private GenericSubtypeMatcher() {}

  static Type selfType(Class<?> flowClass) {
    return freshenCandidateSelfType(flowClass);
  }

  /**
   * Builds an alpha-canonical, bound-aware cache key for a specialized Flow {@link Type} so fresh
   * capture/type-parameter instances with identical co-occurrence and upper/lower bounds hit the
   * same memoization entry in {@link AcyclicFlowValidator}.
   */
  static String canonicalSpecializationKey(Class<?> flowClass, Type flowGenericType) {
    if (flowGenericType instanceof Class<?> && !((Class<?>) flowGenericType).isArray()) {
      return flowClass.getName() + ":" + ((Class<?>) flowGenericType).getName();
    }
    Map<TypeVariable<?>, Integer> varIds = new HashMap<>();
    Deque<IndexedVar> worklist = new ArrayDeque<>();
    StringBuilder sb = new StringBuilder();
    sb.append(flowClass.getName()).append(':');
    appendCanonicalType(flowGenericType, varIds, worklist, sb);
    if (!worklist.isEmpty()) {
      sb.append('|');
      boolean firstVar = true;
      while (!worklist.isEmpty()) {
        IndexedVar indexed = worklist.removeFirst();
        if (!firstVar) {
          sb.append(';');
        }
        firstVar = false;
        sb.append('#').append(indexed.id).append("{^[");
        appendSortedBounds(
            nonObjectBounds(indexed.tv.getBounds()), '&', varIds, worklist, sb);
        sb.append("],v[");
        appendSortedBounds(
            Arrays.asList(lowerBoundsOf(indexed.tv)), ',', varIds, worklist, sb);
        sb.append("]}");
      }
    }
    return sb.toString();
  }

  private static void appendCanonicalType(
      Type type,
      Map<TypeVariable<?>, Integer> varIds,
      Deque<IndexedVar> worklist,
      StringBuilder sb) {
    if (type instanceof TypeVariable<?>) {
      TypeVariable<?> tv = (TypeVariable<?>) type;
      Integer existing = varIds.get(tv);
      int id;
      if (existing != null) {
        id = existing;
      } else {
        id = varIds.size();
        varIds.put(tv, id);
        worklist.addLast(new IndexedVar(tv, id));
      }
      sb.append('#').append(id);
      return;
    }

    Type comp = arrayComponentType(type);
    if (comp != null) {
      appendCanonicalType(comp, varIds, worklist, sb);
      sb.append("[]");
      return;
    }

    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      Class<?> raw = (Class<?>) pt.getRawType();
      if (owner instanceof ParameterizedType) {
        appendCanonicalType(owner, varIds, worklist, sb);
        sb.append('$').append(raw.getSimpleName());
      } else {
        sb.append(raw.getName());
      }
      Type[] args = pt.getActualTypeArguments();
      if (args.length > 0) {
        sb.append('<');
        for (int i = 0; i < args.length; i++) {
          if (i > 0) {
            sb.append(',');
          }
          appendCanonicalType(args[i], varIds, worklist, sb);
        }
        sb.append('>');
      }
      return;
    }

    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      Type[] lowers = wt.getLowerBounds();
      if (lowers.length > 0) {
        sb.append("? super ");
        appendSortedBounds(Arrays.asList(lowers), '&', varIds, worklist, sb);
      } else {
        List<Type> uppers = nonObjectBounds(wt.getUpperBounds());
        if (uppers.isEmpty()) {
          sb.append('?');
        } else {
          sb.append("? extends ");
          appendSortedBounds(uppers, '&', varIds, worklist, sb);
        }
      }
      return;
    }

    if (type instanceof Class<?>) {
      sb.append(((Class<?>) type).getName());
      return;
    }

    sb.append(type.getTypeName());
  }

  private static void appendSortedBounds(
      List<Type> bounds,
      char separator,
      Map<TypeVariable<?>, Integer> varIds,
      Deque<IndexedVar> worklist,
      StringBuilder sb) {
    if (bounds.isEmpty()) {
      return;
    }
    if (bounds.size() == 1) {
      appendCanonicalType(bounds.get(0), varIds, worklist, sb);
      return;
    }
    List<Type> sorted = new ArrayList<>(bounds);
    sorted.sort(Comparator.comparing(b -> boundSortKey(b, varIds, new HashSet<>(), 0)));
    List<String> rendered = new ArrayList<>(sorted.size());
    for (Type b : sorted) {
      StringBuilder part = new StringBuilder();
      appendCanonicalType(b, varIds, worklist, part);
      String s = part.toString();
      if (!rendered.contains(s)) {
        rendered.add(s);
      }
    }
    for (int i = 0; i < rendered.size(); i++) {
      if (i > 0) {
        sb.append(separator);
      }
      sb.append(rendered.get(i));
    }
  }

  private static String boundSortKey(
      Type type,
      Map<TypeVariable<?>, Integer> assignedVarIds,
      Set<TypeVariable<?>> visiting,
      int depth) {
    if (depth > 4) {
      return "...";
    }
    if (type instanceof TypeVariable<?>) {
      TypeVariable<?> tv = (TypeVariable<?>) type;
      Integer assigned = assignedVarIds.get(tv);
      if (assigned != null) {
        return "#" + assigned;
      }
      if (!visiting.add(tv)) {
        return "?CYCLE";
      }
      try {
        List<String> upKeys = new ArrayList<>();
        for (Type u : nonObjectBounds(tv.getBounds())) {
          upKeys.add(boundSortKey(u, assignedVarIds, visiting, depth + 1));
        }
        Collections.sort(upKeys);
        List<String> lowKeys = new ArrayList<>();
        for (Type l : lowerBoundsOf(tv)) {
          lowKeys.add(boundSortKey(l, assignedVarIds, visiting, depth + 1));
        }
        Collections.sort(lowKeys);
        return "?TV{" + String.join("&", upKeys) + "|" + String.join(",", lowKeys) + "}";
      } finally {
        visiting.remove(tv);
      }
    }
    Type comp = arrayComponentType(type);
    if (comp != null) {
      return boundSortKey(comp, assignedVarIds, visiting, depth + 1) + "[]";
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      Class<?> raw = (Class<?>) pt.getRawType();
      StringBuilder sb = new StringBuilder();
      if (owner instanceof ParameterizedType) {
        sb.append(boundSortKey(owner, assignedVarIds, visiting, depth + 1))
            .append('$')
            .append(raw.getSimpleName());
      } else {
        sb.append(raw.getName());
      }
      Type[] args = pt.getActualTypeArguments();
      if (args.length > 0) {
        sb.append('<');
        for (int i = 0; i < args.length; i++) {
          if (i > 0) {
            sb.append(',');
          }
          sb.append(boundSortKey(args[i], assignedVarIds, visiting, depth + 1));
        }
        sb.append('>');
      }
      return sb.toString();
    }
    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      Type[] lowers = wt.getLowerBounds();
      if (lowers.length > 0) {
        List<String> keys = new ArrayList<>();
        for (Type l : lowers) {
          keys.add(boundSortKey(l, assignedVarIds, visiting, depth + 1));
        }
        Collections.sort(keys);
        return "? super " + String.join("&", keys);
      }
      List<Type> uppers = nonObjectBounds(wt.getUpperBounds());
      if (uppers.isEmpty()) {
        return "?";
      }
      List<String> keys = new ArrayList<>();
      for (Type u : uppers) {
        keys.add(boundSortKey(u, assignedVarIds, visiting, depth + 1));
      }
      Collections.sort(keys);
      return "? extends " + String.join("&", keys);
    }
    if (type instanceof Class<?>) {
      return ((Class<?>) type).getName();
    }
    return type.getTypeName();
  }

  private static List<Type> nonObjectBounds(Type[] bounds) {
    List<Type> out = new ArrayList<>(bounds.length);
    for (Type b : bounds) {
      if (!b.equals(Object.class)) {
        out.add(b);
      }
    }
    return out;
  }

  private static final class IndexedVar {
    final TypeVariable<?> tv;
    final int id;

    IndexedVar(TypeVariable<?> tv, int id) {
      this.tv = tv;
      this.id = id;
    }
  }

  @Nullable
  static Type matchCandidateType(
      Type callerFlowType,
      FactoryOfFlowTypeFactories<?> factory,
      Class<?> targetRawClass,
      Class<?> candidateClass) {
    if (!targetRawClass.isAssignableFrom(candidateClass)) {
      return null;
    }

    Type effectiveTargetType =
        specializeTargetTypeForCaller(
            callerFlowType, factory.getDeclaringFlowType(), factory.getTargetFlowGenericType());
    Type candidateSelf = freshenCandidateSelfType(candidateClass);
    if (!(effectiveTargetType instanceof ParameterizedType)) {
      return candidateSelf;
    }

    ParameterizedType expectedTargetParam = (ParameterizedType) effectiveTargetType;
    Type candidateAsTarget = resolveSupertype(candidateSelf, targetRawClass);
    if (!(candidateAsTarget instanceof ParameterizedType)) {
      // JLS §5.1.9: a raw type converts to G<T1, ..., Tn> without an unchecked conversion
      // if and only if every type argument (including any parameterized owner) is '?'.
      return isAllUnboundedWildcards(expectedTargetParam) ? candidateSelf : null;
    }

    ConstraintEnv env = new ConstraintEnv();
    collectReachableTypeVariables(expectedTargetParam, env, env.trackedVars);
    collectReachableTypeVariables(candidateSelf, env, env.trackedVars);
    Set<TypePair> activeSubtypeChecks = new HashSet<>();
    Set<TypePair> activeCompatibilityChecks = new HashSet<>();
    if (!areParameterizedSupertypesCompatible(
        expectedTargetParam,
        (ParameterizedType) candidateAsTarget,
        env,
        activeSubtypeChecks,
        activeCompatibilityChecks,
        0)) {
      return null;
    }

    return materializeConstrainedType(candidateSelf, env);
  }

  /**
   * Substitutes solved equality bindings into {@code type}, prunes redundant intermediate
   * bound-only capture variables, and replaces any remaining unbound type variables whose bounds
   * changed with fresh {@link CapturedTypeVariable}s so constraints survive into downstream child
   * {@code @FlowFactory} specialization without accumulating hop-depth chains.
   */
  private static Type materializeConstrainedType(Type type, ConstraintEnv env) {
    Type substituted = env.applyBindings(type);
    Set<TypeVariable<?>> reachableVars = new LinkedHashSet<>();
    collectReachableTypeVariables(substituted, env, reachableVars);
    if (reachableVars.isEmpty()) {
      return substituted;
    }

    boolean anyConstraintChange = false;
    for (TypeVariable<?> tv : reachableVars) {
      if (env.hasExtraBounds(tv) || hasBoundChangedUnderBindings(tv, env)) {
        anyConstraintChange = true;
        break;
      }
    }
    if (!anyConstraintChange) {
      return substituted;
    }

    Set<TypeVariable<?>> surfaceVars = new HashSet<>();
    collectDirectTypeVariables(substituted, surfaceVars);

    Map<TypeVariable<?>, Set<Type>> uppersMap = new HashMap<>();
    Map<TypeVariable<?>, Set<Type>> lowersMap = new HashMap<>();
    for (TypeVariable<?> tv : reachableVars) {
      Set<Type> ups = new LinkedHashSet<>();
      for (Type rawU : env.effectiveUpperBounds(tv)) {
        Type u = env.applyBindings(rawU);
        if (!u.equals(Object.class) && !u.equals(tv)) {
          ups.add(u);
        }
      }
      Set<Type> lows = new LinkedHashSet<>();
      for (Type rawL : env.effectiveLowerBounds(tv)) {
        Type l = env.applyBindings(rawL);
        if (!l.equals(tv)) {
          lows.add(l);
        }
      }
      uppersMap.put(tv, ups);
      lowersMap.put(tv, lows);
    }

    for (TypeVariable<?> tv : reachableVars) {
      Set<Type> tvUppers = uppersMap.get(tv);
      if (tvUppers != null) {
        for (Type u : new ArrayList<>(tvUppers)) {
          if (u instanceof TypeVariable<?> && reachableVars.contains(u) && !u.equals(tv)) {
            Set<Type> uLowers = lowersMap.get((TypeVariable<?>) u);
            if (uLowers != null) {
              uLowers.add(tv);
            }
          }
        }
      }
      Set<Type> tvLowers = lowersMap.get(tv);
      if (tvLowers != null) {
        for (Type l : new ArrayList<>(tvLowers)) {
          if (l instanceof TypeVariable<?> && reachableVars.contains(l) && !l.equals(tv)) {
            Set<Type> lUppers = uppersMap.get((TypeVariable<?>) l);
            if (lUppers != null) {
              lUppers.add(tv);
            }
          }
        }
      }
    }

    Set<TypeVariable<?>> activeVars = new LinkedHashSet<>(reachableVars);
    pruneRedundantAuxiliaryVariables(activeVars, surfaceVars, uppersMap, lowersMap);

    Set<TypeVariable<?>> needsCapture = new HashSet<>();
    for (TypeVariable<?> tv : activeVars) {
      Set<Type> ups = uppersMap.get(tv);
      Set<Type> lows = lowersMap.get(tv);
      if (!Objects.equals(ups, new LinkedHashSet<>(nonObjectBounds(tv.getBounds())))
          || !Objects.equals(lows, new LinkedHashSet<>(Arrays.asList(lowerBoundsOf(tv))))) {
        needsCapture.add(tv);
      }
    }
    if (needsCapture.isEmpty()) {
      return substituted;
    }

    boolean changed = true;
    while (changed) {
      changed = false;
      for (TypeVariable<?> tv : activeVars) {
        if (!needsCapture.contains(tv)
            && referencesAnyVariableInMaps(tv, uppersMap, lowersMap, needsCapture)) {
          needsCapture.add(tv);
          changed = true;
        }
      }
    }

    Map<TypeVariable<?>, Type> capSubst = new HashMap<>();
    Map<TypeVariable<?>, CapturedTypeVariable> freshCaps = new HashMap<>();
    for (TypeVariable<?> tv : needsCapture) {
      CapturedTypeVariable cap = new CapturedTypeVariable("CAP#" + tv.getName());
      capSubst.put(tv, cap);
      freshCaps.put(tv, cap);
    }

    for (Map.Entry<TypeVariable<?>, CapturedTypeVariable> entry : freshCaps.entrySet()) {
      TypeVariable<?> tv = entry.getKey();
      CapturedTypeVariable cap = entry.getValue();

      List<Type> uppers = new ArrayList<>();
      Set<Type> rawUppers = uppersMap.get(tv);
      if (rawUppers != null) {
        for (Type rawUpper : rawUppers) {
          Type u = substituteTypeVariables(rawUpper, capSubst);
          if (!u.equals(Object.class) && !u.equals(cap) && !uppers.contains(u)) {
            uppers.add(u);
          }
        }
      }
      List<Type> lowers = new ArrayList<>();
      Set<Type> rawLowers = lowersMap.get(tv);
      if (rawLowers != null) {
        for (Type rawLower : rawLowers) {
          Type l = substituteTypeVariables(rawLower, capSubst);
          if (!l.equals(cap) && !lowers.contains(l)) {
            lowers.add(l);
          }
        }
      }
      Type[] upperArr = uppers.isEmpty() ? OBJECT_BOUND : uppers.toArray(new Type[0]);
      Type[] lowerArr = lowers.isEmpty() ? EMPTY_TYPES : lowers.toArray(new Type[0]);
      cap.initBounds(upperArr, lowerArr);
    }

    return substituteTypeVariables(substituted, capSubst);
  }

  private static void pruneRedundantAuxiliaryVariables(
      Set<TypeVariable<?>> activeVars,
      Set<TypeVariable<?>> surfaceVars,
      Map<TypeVariable<?>, Set<Type>> uppersMap,
      Map<TypeVariable<?>, Set<Type>> lowersMap) {
    Set<TypeVariable<?>> structuralVars = new HashSet<>();
    for (TypeVariable<?> tv : activeVars) {
      Set<Type> ups = uppersMap.get(tv);
      if (ups != null) {
        for (Type u : ups) {
          collectCompoundReferencedVariables(u, structuralVars);
        }
      }
      Set<Type> lows = lowersMap.get(tv);
      if (lows != null) {
        for (Type l : lows) {
          collectCompoundReferencedVariables(l, structuralVars);
        }
      }
    }

    boolean changed = true;
    while (changed) {
      changed = false;
      for (TypeVariable<?> x : new ArrayList<>(activeVars)) {
        if (surfaceVars.contains(x) || structuralVars.contains(x)) {
          continue;
        }
        Set<Type> xUppers = uppersMap.get(x);
        Set<Type> xLowers = lowersMap.get(x);
        if (xUppers == null || xLowers == null) {
          continue;
        }
        if (xUppers.isEmpty()) {
          // Witness x := Object satisfies L <: x <: Object for all reference bounds L.
          activeVars.remove(x);
          uppersMap.remove(x);
          lowersMap.remove(x);
          for (TypeVariable<?> z : activeVars) {
            Set<Type> zUppers = uppersMap.get(z);
            if (zUppers != null) {
              zUppers.remove(x);
            }
            Set<Type> zLowers = lowersMap.get(z);
            if (zLowers != null) {
              zLowers.remove(x);
            }
          }
          changed = true;
          continue;
        }
        if (xLowers.size() == 1) {
          Type onlyLower = xLowers.iterator().next();
          if (onlyLower instanceof TypeVariable<?> && activeVars.contains(onlyLower)) {
            substituteAuxiliaryVar(
                x, (TypeVariable<?>) onlyLower, activeVars, uppersMap, lowersMap);
            changed = true;
            continue;
          }
        }
        if (xUppers.size() == 1) {
          Type onlyUpper = xUppers.iterator().next();
          if (onlyUpper instanceof TypeVariable<?> && activeVars.contains(onlyUpper)) {
            substituteAuxiliaryVar(
                x, (TypeVariable<?>) onlyUpper, activeVars, uppersMap, lowersMap);
            changed = true;
          }
        }
      }
    }
  }

  private static void substituteAuxiliaryVar(
      TypeVariable<?> x,
      TypeVariable<?> target,
      Set<TypeVariable<?>> activeVars,
      Map<TypeVariable<?>, Set<Type>> uppersMap,
      Map<TypeVariable<?>, Set<Type>> lowersMap) {
    Set<Type> xUppers = uppersMap.remove(x);
    Set<Type> xLowers = lowersMap.remove(x);
    activeVars.remove(x);
    Set<Type> targetUppers = uppersMap.get(target);
    Set<Type> targetLowers = lowersMap.get(target);
    if (xUppers != null && targetUppers != null) {
      for (Type u : xUppers) {
        if (!u.equals(target)) {
          targetUppers.add(u);
          if (u instanceof TypeVariable<?> && activeVars.contains(u)) {
            Set<Type> uLowers = lowersMap.get((TypeVariable<?>) u);
            if (uLowers != null) {
              uLowers.add(target);
            }
          }
        }
      }
    }
    if (xLowers != null && targetLowers != null) {
      for (Type l : xLowers) {
        if (!l.equals(target)) {
          targetLowers.add(l);
          if (l instanceof TypeVariable<?> && activeVars.contains(l)) {
            Set<Type> lUppers = uppersMap.get((TypeVariable<?>) l);
            if (lUppers != null) {
              lUppers.add(target);
            }
          }
        }
      }
    }
    for (TypeVariable<?> z : activeVars) {
      Set<Type> zUppers = uppersMap.get(z);
      if (zUppers != null && zUppers.remove(x) && !z.equals(target)) {
        zUppers.add(target);
        if (targetLowers != null) {
          targetLowers.add(z);
        }
      }
      Set<Type> zLowers = lowersMap.get(z);
      if (zLowers != null && zLowers.remove(x) && !z.equals(target)) {
        zLowers.add(target);
        if (targetUppers != null) {
          targetUppers.add(z);
        }
      }
    }
  }

  private static void collectCompoundReferencedVariables(Type bound, Set<TypeVariable<?>> out) {
    if (bound instanceof ParameterizedType
        || bound instanceof WildcardType
        || bound instanceof GenericArrayType) {
      collectDirectTypeVariables(bound, out);
    }
  }

  private static void collectDirectTypeVariables(Type type, Set<TypeVariable<?>> out) {
    if (type instanceof TypeVariable<?>) {
      out.add((TypeVariable<?>) type);
      return;
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      if (owner != null) {
        collectDirectTypeVariables(owner, out);
      }
      for (Type arg : pt.getActualTypeArguments()) {
        collectDirectTypeVariables(arg, out);
      }
      return;
    }
    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      for (Type u : wt.getUpperBounds()) {
        collectDirectTypeVariables(u, out);
      }
      for (Type l : wt.getLowerBounds()) {
        collectDirectTypeVariables(l, out);
      }
      return;
    }
    if (type instanceof GenericArrayType) {
      collectDirectTypeVariables(((GenericArrayType) type).getGenericComponentType(), out);
    }
  }

  private static boolean hasBoundChangedUnderBindings(TypeVariable<?> tv, ConstraintEnv env) {
    if (env.bindings.isEmpty()) {
      return false;
    }
    for (Type upper : tv.getBounds()) {
      if (!env.applyBindings(upper).equals(upper)) {
        return true;
      }
    }
    for (Type lower : lowerBoundsOf(tv)) {
      if (!env.applyBindings(lower).equals(lower)) {
        return true;
      }
    }
    return false;
  }

  private static boolean referencesAnyVariableInMaps(
      TypeVariable<?> tv,
      Map<TypeVariable<?>, Set<Type>> uppersMap,
      Map<TypeVariable<?>, Set<Type>> lowersMap,
      Set<TypeVariable<?>> targets) {
    Set<Type> ups = uppersMap.get(tv);
    if (ups != null) {
      for (Type upper : ups) {
        if (containsAnyVariable(upper, targets)) {
          return true;
        }
      }
    }
    Set<Type> lows = lowersMap.get(tv);
    if (lows != null) {
      for (Type lower : lows) {
        if (containsAnyVariable(lower, targets)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean containsAnyVariable(Type type, Set<TypeVariable<?>> targets) {
    if (type instanceof TypeVariable<?>) {
      return targets.contains(type);
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      if (owner != null && containsAnyVariable(owner, targets)) {
        return true;
      }
      for (Type arg : pt.getActualTypeArguments()) {
        if (containsAnyVariable(arg, targets)) {
          return true;
        }
      }
      return false;
    }
    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      for (Type upper : wt.getUpperBounds()) {
        if (containsAnyVariable(upper, targets)) {
          return true;
        }
      }
      for (Type lower : wt.getLowerBounds()) {
        if (containsAnyVariable(lower, targets)) {
          return true;
        }
      }
      return false;
    }
    if (type instanceof GenericArrayType) {
      return containsAnyVariable(((GenericArrayType) type).getGenericComponentType(), targets);
    }
    return false;
  }

  private static void collectReachableTypeVariables(
      Type type, ConstraintEnv env, Set<TypeVariable<?>> out) {
    Type resolved = env.deref(type);
    if (resolved instanceof TypeVariable<?>) {
      TypeVariable<?> tv = (TypeVariable<?>) resolved;
      if (out.add(tv)) {
        for (Type upper : env.effectiveUpperBounds(tv)) {
          collectReachableTypeVariables(upper, env, out);
        }
        for (Type lower : env.effectiveLowerBounds(tv)) {
          collectReachableTypeVariables(lower, env, out);
        }
      }
      return;
    }
    if (resolved instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) resolved;
      Type owner = pt.getOwnerType();
      if (owner != null) {
        collectReachableTypeVariables(owner, env, out);
      }
      for (Type arg : pt.getActualTypeArguments()) {
        collectReachableTypeVariables(arg, env, out);
      }
      return;
    }
    if (resolved instanceof WildcardType) {
      WildcardType wt = (WildcardType) resolved;
      for (Type upper : wt.getUpperBounds()) {
        collectReachableTypeVariables(upper, env, out);
      }
      for (Type lower : wt.getLowerBounds()) {
        collectReachableTypeVariables(lower, env, out);
      }
      return;
    }
    if (resolved instanceof GenericArrayType) {
      collectReachableTypeVariables(((GenericArrayType) resolved).getGenericComponentType(), env, out);
    }
  }

  private static Type specializeTargetTypeForCaller(
      Type callerFlowType,
      @Nullable Class<?> declaringFlowClass,
      Type declaredTargetType) {
    Class<?> callerRaw = rawClass(callerFlowType);
    if (declaringFlowClass == null || !declaringFlowClass.isAssignableFrom(callerRaw)) {
      return freshenReflectionTypeVariables(declaredTargetType);
    }
    if (!isRawGenericClass(declaringFlowClass)) {
      return freshenReflectionTypeVariables(declaredTargetType);
    }

    Type callerAsDeclaring = resolveSupertype(callerFlowType, declaringFlowClass);
    if (!(callerAsDeclaring instanceof ParameterizedType)) {
      // JLS §4.8: static member signatures are not erased on raw types; preserve the declared
      // factory type and any method type-variable bounds.
      return freshenReflectionTypeVariables(declaredTargetType);
    }

    Map<String, Type> byName = new HashMap<>();
    Type cursor = callerAsDeclaring;
    while (cursor instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) cursor;
      Class<?> raw = (Class<?>) pt.getRawType();
      TypeVariable<?>[] declaringParams = raw.getTypeParameters();
      Type[] callerArgs = captureWildcardArguments(declaringParams, pt.getActualTypeArguments());
      for (int i = 0; i < declaringParams.length && i < callerArgs.length; i++) {
        byName.putIfAbsent(declaringParams[i].getName(), callerArgs[i]);
      }
      cursor = pt.getOwnerType();
    }
    return freshenReflectionTypeVariables(
        substituteTypeVariablesByName(declaredTargetType, byName, new HashMap<>()));
  }

  private static Type freshenReflectionTypeVariables(Type type) {
    List<TypeVariable<?>> reflectionVars = new ArrayList<>();
    Set<TypeVariable<?>> seen = new HashSet<>();
    collectReflectionTypeVariables(type, seen, reflectionVars);
    if (reflectionVars.isEmpty()) {
      return type;
    }
    Map<TypeVariable<?>, Type> alpha = new HashMap<>();
    List<CapturedTypeVariable> freshVars = new ArrayList<>(reflectionVars.size());
    for (TypeVariable<?> tv : reflectionVars) {
      CapturedTypeVariable fresh = new CapturedTypeVariable(tv.getName());
      alpha.put(tv, fresh);
      freshVars.add(fresh);
    }
    for (int i = 0; i < reflectionVars.size(); i++) {
      TypeVariable<?> tv = reflectionVars.get(i);
      CapturedTypeVariable fresh = freshVars.get(i);
      Type[] origBounds = tv.getBounds();
      Type[] substBounds = new Type[origBounds.length];
      for (int j = 0; j < origBounds.length; j++) {
        substBounds[j] = substituteTypeVariables(origBounds[j], alpha);
      }
      fresh.initBounds(substBounds, EMPTY_TYPES);
    }
    return substituteTypeVariables(type, alpha);
  }

  private static void collectReflectionTypeVariables(
      Type type, Set<TypeVariable<?>> seen, List<TypeVariable<?>> out) {
    if (type instanceof TypeVariable<?>) {
      TypeVariable<?> tv = (TypeVariable<?>) type;
      if (!(tv instanceof CapturedTypeVariable) && seen.add(tv)) {
        out.add(tv);
        for (Type bound : tv.getBounds()) {
          collectReflectionTypeVariables(bound, seen, out);
        }
      }
      return;
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      if (owner != null) {
        collectReflectionTypeVariables(owner, seen, out);
      }
      for (Type arg : pt.getActualTypeArguments()) {
        collectReflectionTypeVariables(arg, seen, out);
      }
      return;
    }
    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      for (Type upper : wt.getUpperBounds()) {
        collectReflectionTypeVariables(upper, seen, out);
      }
      for (Type lower : wt.getLowerBounds()) {
        collectReflectionTypeVariables(lower, seen, out);
      }
      return;
    }
    if (type instanceof GenericArrayType) {
      collectReflectionTypeVariables(
          ((GenericArrayType) type).getGenericComponentType(), seen, out);
    }
  }

  /**
   * Applies JLS §5.1.10 capture conversion to top-level wildcard type arguments of a specialized
   * caller Flow type so downstream step parameter types see concrete capture variables rather than
   * raw wildcards inside nested invariant type arguments.
   */
  private static Type[] captureWildcardArguments(
      TypeVariable<?>[] typeParams, Type[] actualArgs) {
    boolean hasWildcard = false;
    for (Type arg : actualArgs) {
      if (arg instanceof WildcardType) {
        hasWildcard = true;
        break;
      }
    }
    if (!hasWildcard) {
      return actualArgs;
    }

    int len = Math.min(typeParams.length, actualArgs.length);
    Type[] captured = actualArgs.clone();
    @Nullable CapturedTypeVariable[] freshVars = new CapturedTypeVariable[len];
    Map<TypeVariable<?>, Type> theta = new HashMap<>();

    for (int i = 0; i < len; i++) {
      if (actualArgs[i] instanceof WildcardType) {
        CapturedTypeVariable cap = new CapturedTypeVariable("CAP#" + i);
        captured[i] = cap;
        freshVars[i] = cap;
      }
      theta.put(typeParams[i], captured[i]);
    }

    for (int i = 0; i < len; i++) {
      CapturedTypeVariable cap = freshVars[i];
      if (cap != null) {
        WildcardType wt = (WildcardType) actualArgs[i];
        List<Type> uppers = new ArrayList<>();
        for (Type wUpper : effectiveUpperBounds(wt)) {
          if (!wUpper.equals(Object.class) && !uppers.contains(wUpper)) {
            uppers.add(wUpper);
          }
        }
        for (Type paramBound : typeParams[i].getBounds()) {
          Type substBound = substituteTypeVariables(paramBound, theta);
          if (!substBound.equals(Object.class) && !uppers.contains(substBound)) {
            uppers.add(substBound);
          }
        }
        Type[] upperArr = uppers.isEmpty() ? OBJECT_BOUND : uppers.toArray(new Type[0]);
        cap.initBounds(upperArr, wt.getLowerBounds());
      }
    }
    return captured;
  }

  private static boolean isAllUnboundedWildcards(ParameterizedType pt) {
    Type owner = pt.getOwnerType();
    if (owner instanceof ParameterizedType
        && !isAllUnboundedWildcards((ParameterizedType) owner)) {
      return false;
    }
    for (Type arg : pt.getActualTypeArguments()) {
      if (!isUnboundedWildcard(arg)) {
        return false;
      }
    }
    return true;
  }

  private static boolean isUnboundedWildcard(Type type) {
    if (!(type instanceof WildcardType)) {
      return false;
    }
    WildcardType wt = (WildcardType) type;
    if (wt.getLowerBounds().length > 0) {
      return false;
    }
    for (Type upper : wt.getUpperBounds()) {
      if (!upper.equals(Object.class)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Checks JLS §4.10.2 parameterized supertype compatibility ({@code actual <: expected} when both
   * have the same raw class): each type argument must satisfy JLS §4.5.1 containment ({@code
   * actualArg <= expectedArg}).
   */
  private static boolean areParameterizedSupertypesCompatible(
      ParameterizedType expected,
      ParameterizedType actual,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    if (!expected.getRawType().equals(actual.getRawType())) {
      return false;
    }

    Type expectedOwner = expected.getOwnerType();
    Type actualOwner = actual.getOwnerType();
    if (expectedOwner instanceof ParameterizedType && actualOwner instanceof ParameterizedType) {
      if (!areParameterizedSupertypesCompatible(
          (ParameterizedType) expectedOwner,
          (ParameterizedType) actualOwner,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    } else if (expectedOwner instanceof ParameterizedType) {
      return false;
    }

    Type[] expectedArgs = expected.getActualTypeArguments();
    Type[] actualArgs = actual.getActualTypeArguments();
    if (expectedArgs.length != actualArgs.length) {
      return false;
    }

    for (int i = 0; i < expectedArgs.length; i++) {
      if (!doesTypeArgumentContain(
          expectedArgs[i],
          actualArgs[i],
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Checks JLS §4.5.1 type argument containment ({@code actual <= expected}). Wildcard containment
   * applies ONLY when {@code expected} itself is a wildcard; non-wildcard arguments are invariant
   * and require exact type equivalence ({@link #isSameType}).
   */
  private static boolean doesTypeArgumentContain(
      Type expected,
      Type actual,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    if (expected instanceof WildcardType) {
      WildcardType wildcard = (WildcardType) expected;
      if (isUnboundedWildcard(wildcard)) {
        return true;
      }
      for (Type upper : effectiveUpperBounds(wildcard)) {
        Type substUpper = env.applyBindings(upper);
        if (!substUpper.equals(Object.class)
            && !canBeSubtypeOf(
                actual,
                substUpper,
                env,
                activeSubtypeChecks,
                activeCompatibilityChecks,
                depth + 1)) {
          return false;
        }
      }
      for (Type lower : wildcard.getLowerBounds()) {
        Type substLower = env.applyBindings(lower);
        if (!canBeSubtypeOf(
            substLower,
            actual,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1)) {
          return false;
        }
      }
      return true;
    }

    return isSameType(
        expected, actual, env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1);
  }

  /**
   * Checks exact Java type equivalence ({@code left == right}) modulo unification of uninstantiated
   * {@link TypeVariable}s. Unlike {@link #doesTypeArgumentContain}, wildcards inside nested type
   * arguments must match equivalent wildcards rather than accepting arbitrary subtypes.
   */
  private static boolean isSameType(
      Type rawLeft,
      Type rawRight,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    Type left = env.deref(rawLeft);
    Type right = env.deref(rawRight);

    if (right instanceof TypeVariable<?>) {
      return unifyTypeVariable(
          (TypeVariable<?>) right,
          left,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    }

    if (left instanceof TypeVariable<?>) {
      return unifyTypeVariable(
          (TypeVariable<?>) left,
          right,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    }

    if (left instanceof WildcardType || right instanceof WildcardType) {
      if (!(left instanceof WildcardType && right instanceof WildcardType)) {
        return false;
      }
      WildcardType wl = (WildcardType) left;
      WildcardType wr = (WildcardType) right;
      Type[] ll = wl.getLowerBounds();
      Type[] lr = wr.getLowerBounds();
      if (ll.length != lr.length) {
        return false;
      }
      for (int i = 0; i < ll.length; i++) {
        if (!isSameType(
            ll[i], lr[i], env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1)) {
          return false;
        }
      }
      Type[] ul = effectiveUpperBounds(wl);
      Type[] ur = effectiveUpperBounds(wr);
      if (ul.length != ur.length) {
        return false;
      }
      for (int i = 0; i < ul.length; i++) {
        if (!isSameType(
            ul[i], ur[i], env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1)) {
          return false;
        }
      }
      return true;
    }

    Type leftComp = arrayComponentType(left);
    Type rightComp = arrayComponentType(right);
    if (leftComp != null || rightComp != null) {
      if (leftComp == null || rightComp == null) {
        return false;
      }
      if (isPrimitiveClass(leftComp) || isPrimitiveClass(rightComp)) {
        return leftComp.equals(rightComp);
      }
      return isSameType(
          leftComp, rightComp, env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1);
    }

    if (left instanceof ParameterizedType && right instanceof ParameterizedType) {
      ParameterizedType pl = (ParameterizedType) left;
      ParameterizedType pr = (ParameterizedType) right;
      if (!pl.getRawType().equals(pr.getRawType())) {
        return false;
      }
      Type ol = pl.getOwnerType();
      Type or = pr.getOwnerType();
      if (ol != null || or != null) {
        if (ol == null
            || or == null
            || !isSameType(
                ol, or, env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1)) {
          return false;
        }
      }
      Type[] al = pl.getActualTypeArguments();
      Type[] ar = pr.getActualTypeArguments();
      if (al.length != ar.length) {
        return false;
      }
      for (int i = 0; i < al.length; i++) {
        if (!isSameType(
            al[i], ar[i], env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1)) {
          return false;
        }
      }
      return true;
    }

    if (left instanceof ParameterizedType || right instanceof ParameterizedType) {
      return false;
    }

    return left.equals(right);
  }

  private static boolean unifyTypeVariable(
      TypeVariable<?> tv,
      Type other,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    Type resolvedTv = env.deref(tv);
    Type resolvedOther = env.deref(other);
    if (resolvedOther instanceof WildcardType || isPrimitiveClass(resolvedOther)) {
      return false;
    }
    if (!(resolvedTv instanceof TypeVariable<?>)) {
      if (resolvedTv instanceof WildcardType || isPrimitiveClass(resolvedTv)) {
        return false;
      }
      return isSameType(
          resolvedTv,
          resolvedOther,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    }

    TypeVariable<?> unboundTv = (TypeVariable<?>) resolvedTv;
    if (unboundTv.equals(resolvedOther)) {
      return true;
    }

    // Occurs-check: reject recursive/infinite substitutions such as T = List<T>.
    if (occursIn(unboundTv, resolvedOther, env)) {
      return false;
    }

    List<Type> priorUppers = env.rawUpperBounds(unboundTv);
    List<Type> priorLowers = env.rawLowerBounds(unboundTv);
    env.bind(unboundTv, resolvedOther);

    if (resolvedOther instanceof TypeVariable<?>) {
      TypeVariable<?> otherTv = (TypeVariable<?>) resolvedOther;
      for (Type rawUpper : priorUppers) {
        Type upper = env.applyBindings(rawUpper);
        if (!constrainUpperBound(
            otherTv,
            upper,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1)) {
          return false;
        }
      }
      for (Type rawLower : priorLowers) {
        Type lower = env.applyBindings(rawLower);
        if (!constrainLowerBound(
            otherTv,
            lower,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1)) {
          return false;
        }
      }
      return recheckTrackedBounds(
          env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1);
    }

    for (Type rawUpper : priorUppers) {
      Type substitutedUpper = env.applyBindings(rawUpper);
      if (!canBeSubtypeOf(
          resolvedOther,
          substitutedUpper,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    }
    for (Type rawLower : priorLowers) {
      Type substitutedLower = env.applyBindings(rawLower);
      if (!canBeSubtypeOf(
          substitutedLower,
          resolvedOther,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    }
    return recheckTrackedBounds(env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1);
  }

  private static boolean recheckTrackedBounds(
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    List<TypeVariable<?>> snapshotVars = new ArrayList<>(env.trackedVars);
    for (TypeVariable<?> tv : snapshotVars) {
      if (!env.deref(tv).equals(tv)) {
        continue;
      }
      List<Type> uppers = env.effectiveUpperBounds(tv);
      List<Type> lowers = env.effectiveLowerBounds(tv);
      for (Type lower : lowers) {
        for (Type upper : uppers) {
          if (!upper.equals(Object.class)
              && !canBeSubtypeOf(
                  lower,
                  upper,
                  env,
                  activeSubtypeChecks,
                  activeCompatibilityChecks,
                  depth + 1)) {
            return false;
          }
        }
      }
      for (int i = 0; i < uppers.size(); i++) {
        Type u1 = uppers.get(i);
        if (u1.equals(Object.class)) {
          continue;
        }
        for (int j = i + 1; j < uppers.size(); j++) {
          Type u2 = uppers.get(j);
          if (u2.equals(Object.class)) {
            continue;
          }
          if (!areUpperBoundsCompatible(
              u1,
              u2,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1)) {
            return false;
          }
        }
      }
    }
    return true;
  }

  private static boolean occursIn(TypeVariable<?> target, Type type, ConstraintEnv env) {
    Type resolved = env.deref(type);
    if (resolved instanceof TypeVariable<?>) {
      return target.equals(resolved);
    }
    if (resolved instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) resolved;
      Type owner = pt.getOwnerType();
      if (owner != null && occursIn(target, owner, env)) {
        return true;
      }
      for (Type arg : pt.getActualTypeArguments()) {
        if (occursIn(target, arg, env)) {
          return true;
        }
      }
      return false;
    }
    if (resolved instanceof WildcardType) {
      WildcardType wt = (WildcardType) resolved;
      for (Type upper : wt.getUpperBounds()) {
        if (occursIn(target, upper, env)) {
          return true;
        }
      }
      for (Type lower : wt.getLowerBounds()) {
        if (occursIn(target, lower, env)) {
          return true;
        }
      }
      return false;
    }
    if (resolved instanceof GenericArrayType) {
      return occursIn(target, ((GenericArrayType) resolved).getGenericComponentType(), env);
    }
    return false;
  }

  private static boolean canBeSubtypeOf(
      Type rawSub,
      Type rawSup,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    Type sub = env.applyBindings(rawSub);
    Type sup = env.applyBindings(rawSup);
    if (sup.equals(Object.class) || sub.equals(sup)) {
      return true;
    }

    TypePair pair = new TypePair(sub, sup);
    if (!activeSubtypeChecks.add(pair)) {
      return true;
    }
    try {
      if (sub instanceof WildcardType) {
        for (Type upper : effectiveUpperBounds((WildcardType) sub)) {
          ConstraintEnv.Snapshot snapshot = env.snapshot();
          if (canBeSubtypeOf(
              upper,
              sup,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1)) {
            return true;
          }
          env.restore(snapshot);
        }
        return false;
      }

      if (sup instanceof WildcardType) {
        Type[] lowers = ((WildcardType) sup).getLowerBounds();
        if (lowers.length == 0) {
          return false;
        }
        for (Type lower : lowers) {
          if (!canBeSubtypeOf(
              sub,
              lower,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1)) {
            return false;
          }
        }
        return true;
      }

      if (sub instanceof TypeVariable<?>) {
        return constrainUpperBound(
            (TypeVariable<?>) sub,
            sup,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1);
      }

      if (sup instanceof TypeVariable<?>) {
        if (isPrimitiveClass(sub)) {
          return false;
        }
        return constrainLowerBound(
            (TypeVariable<?>) sup,
            sub,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1);
      }

      Type subComp = arrayComponentType(sub);
      Type supComp = arrayComponentType(sup);
      if (subComp != null || supComp != null) {
        if (subComp != null && supComp != null) {
          if (isPrimitiveClass(subComp) || isPrimitiveClass(supComp)) {
            return subComp.equals(supComp);
          }
          return canBeSubtypeOf(
              subComp,
              supComp,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1);
        }
        if (subComp != null && sup instanceof Class<?>) {
          Class<?> supClass = (Class<?>) sup;
          return supClass.equals(Cloneable.class) || supClass.equals(Serializable.class);
        }
        return false;
      }

      Class<?> subRaw = rawClass(sub);
      Class<?> supRaw = rawClass(sup);
      if (!supRaw.isAssignableFrom(subRaw)) {
        return false;
      }

      if (!(sup instanceof ParameterizedType)) {
        return true;
      }

      Type subAsSup = resolveSupertype(sub, supRaw);
      if (!(subAsSup instanceof ParameterizedType)) {
        return false;
      }
      return areParameterizedSupertypesCompatible(
          (ParameterizedType) sup,
          (ParameterizedType) subAsSup,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    } finally {
      activeSubtypeChecks.remove(pair);
    }
  }

  private static boolean constrainLowerBound(
      TypeVariable<?> rawTv,
      Type rawSub,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    Type resolvedTv = env.deref(rawTv);
    Type sub = env.applyBindings(rawSub);
    if (!(resolvedTv instanceof TypeVariable<?>)) {
      return canBeSubtypeOf(
          sub,
          resolvedTv,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    }
    if (isPrimitiveClass(sub)) {
      return false;
    }
    TypeVariable<?> supTv = (TypeVariable<?>) resolvedTv;
    if (supTv.equals(sub)) {
      return true;
    }
    if (sub instanceof TypeVariable<?>) {
      return constrainUpperBound(
          (TypeVariable<?>) sub,
          supTv,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    }
    if (!env.addExtraLowerBound(supTv, sub)) {
      return true;
    }
    for (Type upper : env.effectiveUpperBounds(supTv)) {
      if (!upper.equals(Object.class)
          && !canBeSubtypeOf(
              sub,
              upper,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1)) {
        return false;
      }
    }
    return true;
  }

  private static boolean constrainUpperBound(
      TypeVariable<?> rawSubTv,
      Type rawSup,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    Type resolvedSub = env.deref(rawSubTv);
    Type sup = env.applyBindings(rawSup);
    if (!(resolvedSub instanceof TypeVariable<?>)) {
      return canBeSubtypeOf(
          resolvedSub,
          sup,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1);
    }
    if (sup.equals(Object.class) || resolvedSub.equals(sup)) {
      return true;
    }
    if (isPrimitiveClass(sup)) {
      return false;
    }

    TypeVariable<?> subTv = (TypeVariable<?>) resolvedSub;
    if (!env.addExtraUpperBound(subTv, sup)) {
      return true;
    }

    List<Type> existingLowers = env.effectiveLowerBounds(subTv);
    List<Type> existingUppers = env.effectiveUpperBounds(subTv);

    if (sup instanceof TypeVariable<?>) {
      TypeVariable<?> supTv = (TypeVariable<?>) sup;
      env.addExtraLowerBound(supTv, subTv);
      for (Type lower : existingLowers) {
        if (!canBeSubtypeOf(
            lower,
            supTv,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1)) {
          return false;
        }
      }
      for (Type supUpper : env.effectiveUpperBounds(supTv)) {
        if (!supUpper.equals(Object.class)
            && !constrainUpperBound(
                subTv,
                supUpper,
                env,
                activeSubtypeChecks,
                activeCompatibilityChecks,
                depth + 1)) {
          return false;
        }
      }
      return true;
    }

    for (Type lower : existingLowers) {
      if (!canBeSubtypeOf(
          lower,
          sup,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    }

    for (Type bound : existingUppers) {
      if (bound.equals(Object.class) || bound.equals(sup)) {
        continue;
      }
      if (!areUpperBoundsCompatible(
          bound,
          sup,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    }
    return true;
  }

  private static boolean areUpperBoundsCompatible(
      Type rawBound,
      Type rawSup,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    Type bound = env.applyBindings(rawBound);
    Type sup = env.applyBindings(rawSup);
    if (bound.equals(Object.class) || sup.equals(Object.class) || bound.equals(sup)) {
      return true;
    }
    TypePair pair = new TypePair(bound, sup);
    TypePair reversePair = new TypePair(sup, bound);
    if (activeCompatibilityChecks.contains(pair)
        || activeCompatibilityChecks.contains(reversePair)) {
      return true;
    }
    activeCompatibilityChecks.add(pair);
    try {
      if (bound instanceof TypeVariable<?>) {
        for (Type bUpper : env.effectiveUpperBounds((TypeVariable<?>) bound)) {
          if (!bUpper.equals(Object.class)
              && !areUpperBoundsCompatible(
                  bUpper,
                  sup,
                  env,
                  activeSubtypeChecks,
                  activeCompatibilityChecks,
                  depth + 1)) {
            return false;
          }
        }
        return true;
      }
      if (sup instanceof TypeVariable<?>) {
        for (Type sUpper : env.effectiveUpperBounds((TypeVariable<?>) sup)) {
          if (!sUpper.equals(Object.class)
              && !areUpperBoundsCompatible(
                  bound,
                  sUpper,
                  env,
                  activeSubtypeChecks,
                  activeCompatibilityChecks,
                  depth + 1)) {
            return false;
          }
        }
        return true;
      }

      Type boundComp = arrayComponentType(bound);
      Type supComp = arrayComponentType(sup);
      if (boundComp != null || supComp != null) {
        if (boundComp != null && supComp != null) {
          if (isPrimitiveClass(boundComp) || isPrimitiveClass(supComp)) {
            return boundComp.equals(supComp);
          }
          return areUpperBoundsCompatible(
              boundComp,
              supComp,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1);
        }
        if (boundComp != null) {
          return canBeSubtypeOf(
              bound,
              sup,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1);
        }
        return canBeSubtypeOf(
            sup,
            bound,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1);
      }

      Class<?> boundRaw = rawClass(bound);
      Class<?> supRaw = rawClass(sup);
      if (!boundRaw.isInterface()
          && !supRaw.isInterface()
          && !boundRaw.isAssignableFrom(supRaw)
          && !supRaw.isAssignableFrom(boundRaw)) {
        return false;
      }
      if (Modifier.isFinal(boundRaw.getModifiers())) {
        return canBeSubtypeOf(
            bound,
            sup,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1);
      }
      if (Modifier.isFinal(supRaw.getModifiers())) {
        return canBeSubtypeOf(
            sup,
            bound,
            env,
            activeSubtypeChecks,
            activeCompatibilityChecks,
            depth + 1);
      }

      for (Class<?> commonRaw : collectCommonGenericSupertypes(boundRaw, supRaw)) {
        Type boundAsCommon = resolveSupertype(bound, commonRaw);
        Type supAsCommon = resolveSupertype(sup, commonRaw);
        if (boundAsCommon instanceof ParameterizedType
            && supAsCommon instanceof ParameterizedType) {
          if (!areParameterizedBoundsJoinable(
              (ParameterizedType) boundAsCommon,
              (ParameterizedType) supAsCommon,
              env,
              activeSubtypeChecks,
              activeCompatibilityChecks,
              depth + 1)) {
            return false;
          }
        }
      }
      return true;
    } finally {
      activeCompatibilityChecks.remove(pair);
    }
  }

  private static boolean areParameterizedBoundsJoinable(
      ParameterizedType p1,
      ParameterizedType p2,
      ConstraintEnv env,
      Set<TypePair> activeSubtypeChecks,
      Set<TypePair> activeCompatibilityChecks,
      int depth) {
    if (depth > MAX_RECURSION_DEPTH) {
      return true;
    }
    if (!p1.getRawType().equals(p2.getRawType())) {
      return false;
    }
    Type o1 = p1.getOwnerType();
    Type o2 = p2.getOwnerType();
    if (o1 instanceof ParameterizedType && o2 instanceof ParameterizedType) {
      if (!areParameterizedBoundsJoinable(
          (ParameterizedType) o1,
          (ParameterizedType) o2,
          env,
          activeSubtypeChecks,
          activeCompatibilityChecks,
          depth + 1)) {
        return false;
      }
    }
    Type[] a1 = p1.getActualTypeArguments();
    Type[] a2 = p2.getActualTypeArguments();
    if (a1.length != a2.length) {
      return false;
    }
    for (int i = 0; i < a1.length; i++) {
      if (!(a1[i] instanceof WildcardType) && !(a2[i] instanceof WildcardType)) {
        if (!isSameType(
            a1[i], a2[i], env, activeSubtypeChecks, activeCompatibilityChecks, depth + 1)) {
          return false;
        }
      } else {
        CapturedTypeVariable witness = new CapturedTypeVariable("JOIN#" + i);
        if (!doesTypeArgumentContain(
                a1[i],
                witness,
                env,
                activeSubtypeChecks,
                activeCompatibilityChecks,
                depth + 1)
            || !doesTypeArgumentContain(
                a2[i],
                witness,
                env,
                activeSubtypeChecks,
                activeCompatibilityChecks,
                depth + 1)) {
          return false;
        }
      }
    }
    return true;
  }

  private static List<Class<?>> collectCommonGenericSupertypes(Class<?> raw1, Class<?> raw2) {
    Set<Class<?>> supertypes1 = new LinkedHashSet<>();
    collectAllSupertypes(raw1, supertypes1);
    List<Class<?>> common = new ArrayList<>();
    Set<Class<?>> visited2 = new HashSet<>();
    Deque<Class<?>> queue = new ArrayDeque<>();
    queue.addLast(raw2);
    visited2.add(raw2);
    while (!queue.isEmpty()) {
      Class<?> cur = queue.removeFirst();
      if (supertypes1.contains(cur) && isRawGenericClass(cur)) {
        common.add(cur);
      }
      Class<?> sup = cur.getSuperclass();
      if (sup != null && visited2.add(sup)) {
        queue.addLast(sup);
      }
      for (Class<?> iface : cur.getInterfaces()) {
        if (visited2.add(iface)) {
          queue.addLast(iface);
        }
      }
    }
    return common;
  }

  private static void collectAllSupertypes(Class<?> start, Set<Class<?>> out) {
    Deque<Class<?>> queue = new ArrayDeque<>();
    queue.addLast(start);
    out.add(start);
    while (!queue.isEmpty()) {
      Class<?> cur = queue.removeFirst();
      Class<?> sup = cur.getSuperclass();
      if (sup != null && out.add(sup)) {
        queue.addLast(sup);
      }
      for (Class<?> iface : cur.getInterfaces()) {
        if (out.add(iface)) {
          queue.addLast(iface);
        }
      }
    }
  }

  private static Type[] effectiveUpperBounds(WildcardType wt) {
    Type[] uppers = wt.getUpperBounds();
    return uppers.length == 0 ? OBJECT_BOUND : uppers;
  }

  private static Type[] lowerBoundsOf(TypeVariable<?> tv) {
    if (tv instanceof CapturedTypeVariable) {
      return ((CapturedTypeVariable) tv).getLowerBounds();
    }
    return EMPTY_TYPES;
  }

  private static Type resolveSupertype(Type startType, Class<?> targetRaw) {
    Type current = startType;
    Class<?> currentRaw = rawClass(current);
    while (!currentRaw.equals(targetRaw)) {
      Type nextGenericSuper = findDirectSupertypeToward(currentRaw, targetRaw);
      if (nextGenericSuper == null) {
        return targetRaw;
      }
      if (current instanceof ParameterizedType) {
        Map<TypeVariable<?>, Type> subst =
            collectTypeParameterSubstitutions((ParameterizedType) current);
        current = substituteTypeVariables(nextGenericSuper, subst);
      } else if (isRawGenericClass(currentRaw)) {
        // JLS §4.8: supertypes of a raw type are erased to raw types.
        current = rawClass(nextGenericSuper);
      } else {
        current = nextGenericSuper;
      }
      currentRaw = rawClass(current);
    }
    return current;
  }

  private static Map<TypeVariable<?>, Type> collectTypeParameterSubstitutions(
      ParameterizedType parameterizedType) {
    Map<TypeVariable<?>, Type> subst = new HashMap<>();
    Type cursor = parameterizedType;
    while (cursor instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) cursor;
      Class<?> raw = (Class<?>) pt.getRawType();
      TypeVariable<?>[] typeParams = raw.getTypeParameters();
      Type[] actualArgs = pt.getActualTypeArguments();
      for (int i = 0; i < typeParams.length && i < actualArgs.length; i++) {
        subst.put(typeParams[i], actualArgs[i]);
      }
      cursor = pt.getOwnerType();
    }
    return subst;
  }

  @Nullable
  private static Type findDirectSupertypeToward(Class<?> currentRaw, Class<?> targetRaw) {
    Type genericSuper = currentRaw.getGenericSuperclass();
    if (genericSuper != null && targetRaw.isAssignableFrom(rawClass(genericSuper))) {
      return genericSuper;
    }
    for (Type genericIface : currentRaw.getGenericInterfaces()) {
      if (targetRaw.isAssignableFrom(rawClass(genericIface))) {
        return genericIface;
      }
    }
    return null;
  }

  private static boolean isRawGenericClass(Class<?> clazz) {
    if (clazz.getTypeParameters().length > 0) {
      return true;
    }
    Class<?> declaring = clazz.getDeclaringClass();
    return declaring != null
        && !Modifier.isStatic(clazz.getModifiers())
        && isRawGenericClass(declaring);
  }

  private static Type freshenCandidateSelfType(Class<?> clazz) {
    Type rawSelf = toParameterizedSelfType(clazz);
    if (!(rawSelf instanceof ParameterizedType)) {
      return rawSelf;
    }
    List<TypeVariable<?>> classVars = new ArrayList<>();
    Type cursor = rawSelf;
    while (cursor instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) cursor;
      Class<?> raw = (Class<?>) pt.getRawType();
      for (TypeVariable<?> tv : raw.getTypeParameters()) {
        if (!classVars.contains(tv)) {
          classVars.add(tv);
        }
      }
      cursor = pt.getOwnerType();
    }
    if (classVars.isEmpty()) {
      return rawSelf;
    }
    Map<TypeVariable<?>, Type> alpha = new HashMap<>();
    Map<TypeVariable<?>, CapturedTypeVariable> freshMap = new HashMap<>();
    for (TypeVariable<?> tv : classVars) {
      CapturedTypeVariable fresh = new CapturedTypeVariable(tv.getName());
      alpha.put(tv, fresh);
      freshMap.put(tv, fresh);
    }
    for (TypeVariable<?> tv : classVars) {
      CapturedTypeVariable fresh = freshMap.get(tv);
      if (fresh != null) {
        Type[] origBounds = tv.getBounds();
        Type[] substBounds = new Type[origBounds.length];
        for (int i = 0; i < origBounds.length; i++) {
          substBounds[i] = substituteTypeVariables(origBounds[i], alpha);
        }
        fresh.initBounds(substBounds, EMPTY_TYPES);
      }
    }
    return substituteTypeVariables(rawSelf, alpha);
  }

  private static Type toParameterizedSelfType(Class<?> clazz) {
    Class<?> declaring = clazz.getDeclaringClass();
    Type owner =
        declaring == null
            ? null
            : (Modifier.isStatic(clazz.getModifiers())
                ? declaring
                : toParameterizedSelfType(declaring));
    TypeVariable<?>[] typeParams = clazz.getTypeParameters();
    if (typeParams.length == 0 && !(owner instanceof ParameterizedType)) {
      return clazz;
    }
    return new SimpleParameterizedType(owner, clazz, typeParams);
  }

  private static Type substituteTypeVariables(Type type, Map<TypeVariable<?>, Type> subst) {
    if (subst.isEmpty()) {
      return type;
    }
    if (type instanceof TypeVariable<?>) {
      Type mapped = subst.get(type);
      return mapped != null ? mapped : type;
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      Type newOwner = owner == null ? null : substituteTypeVariables(owner, subst);
      Type[] args = pt.getActualTypeArguments();
      Type[] newArgs = new Type[args.length];
      boolean changed = !Objects.equals(owner, newOwner);
      for (int i = 0; i < args.length; i++) {
        newArgs[i] = substituteTypeVariables(args[i], subst);
        if (!newArgs[i].equals(args[i])) {
          changed = true;
        }
      }
      return changed ? new SimpleParameterizedType(newOwner, pt.getRawType(), newArgs) : pt;
    }
    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      Type[] upper = wt.getUpperBounds();
      Type[] lower = wt.getLowerBounds();
      Type[] newUpper = new Type[upper.length];
      Type[] newLower = new Type[lower.length];
      boolean changed = false;
      for (int i = 0; i < upper.length; i++) {
        newUpper[i] = substituteTypeVariables(upper[i], subst);
        if (!newUpper[i].equals(upper[i])) {
          changed = true;
        }
      }
      for (int i = 0; i < lower.length; i++) {
        newLower[i] = substituteTypeVariables(lower[i], subst);
        if (!newLower[i].equals(lower[i])) {
          changed = true;
        }
      }
      return changed ? new SimpleWildcardType(newUpper, newLower) : wt;
    }
    if (type instanceof GenericArrayType) {
      GenericArrayType gat = (GenericArrayType) type;
      Type comp = gat.getGenericComponentType();
      Type newComp = substituteTypeVariables(comp, subst);
      if (newComp.equals(comp)) {
        return gat;
      }
      if (newComp instanceof Class<?>) {
        return Array.newInstance((Class<?>) newComp, 0).getClass();
      }
      return new SimpleGenericArrayType(newComp);
    }
    return type;
  }

  private static Type substituteTypeVariablesByName(
      Type type, Map<String, Type> byName, Map<TypeVariable<?>, Type> mergedMethodVars) {
    if (byName.isEmpty()) {
      return type;
    }
    if (type instanceof TypeVariable<?>) {
      TypeVariable<?> tv = (TypeVariable<?>) type;
      Type mapped = byName.get(tv.getName());
      if (mapped == null) {
        return tv;
      }
      if (!(mapped instanceof TypeVariable<?>) || hasOnlyObjectBound(tv)) {
        return mapped;
      }
      Type cached = mergedMethodVars.get(tv);
      if (cached != null) {
        return cached;
      }
      TypeVariable<?> mappedTv = (TypeVariable<?>) mapped;
      CapturedTypeVariable merged = new CapturedTypeVariable("CAP#" + tv.getName());
      mergedMethodVars.put(tv, merged);
      Map<String, Type> selfByName = new HashMap<>(byName);
      selfByName.put(tv.getName(), merged);

      List<Type> existingMappedUppers = new ArrayList<>();
      for (Type b : mappedTv.getBounds()) {
        if (!b.equals(Object.class) && !existingMappedUppers.contains(b)) {
          existingMappedUppers.add(b);
        }
      }
      List<Type> combinedUppers = new ArrayList<>(existingMappedUppers);
      boolean addedAny = false;
      for (Type rawTvBound : tv.getBounds()) {
        if (rawTvBound.equals(Object.class)) {
          continue;
        }
        Type checkForExisting =
            substituteTypeVariablesByName(rawTvBound, byName, mergedMethodVars);
        if (existingMappedUppers.contains(checkForExisting)) {
          continue;
        }
        Type substForMerged =
            substituteTypeVariablesByName(rawTvBound, selfByName, mergedMethodVars);
        if (!substForMerged.equals(Object.class)
            && !substForMerged.equals(merged)
            && !combinedUppers.contains(substForMerged)) {
          combinedUppers.add(substForMerged);
          addedAny = true;
        }
      }
      if (!addedAny) {
        mergedMethodVars.put(tv, mappedTv);
        return mappedTv;
      }
      Type[] upperArr =
          combinedUppers.isEmpty() ? OBJECT_BOUND : combinedUppers.toArray(new Type[0]);
      merged.initBounds(upperArr, lowerBoundsOf(mappedTv));
      return merged;
    }
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type owner = pt.getOwnerType();
      Type newOwner =
          owner == null ? null : substituteTypeVariablesByName(owner, byName, mergedMethodVars);
      Type[] args = pt.getActualTypeArguments();
      Type[] newArgs = new Type[args.length];
      boolean changed = !Objects.equals(owner, newOwner);
      for (int i = 0; i < args.length; i++) {
        newArgs[i] = substituteTypeVariablesByName(args[i], byName, mergedMethodVars);
        if (!newArgs[i].equals(args[i])) {
          changed = true;
        }
      }
      return changed ? new SimpleParameterizedType(newOwner, pt.getRawType(), newArgs) : pt;
    }
    if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      Type[] upper = wt.getUpperBounds();
      Type[] lower = wt.getLowerBounds();
      Type[] newUpper = new Type[upper.length];
      Type[] newLower = new Type[lower.length];
      boolean changed = false;
      for (int i = 0; i < upper.length; i++) {
        Type substituted = substituteTypeVariablesByName(upper[i], byName, mergedMethodVars);
        newUpper[i] = substituted instanceof WildcardType ? upper[i] : substituted;
        if (!newUpper[i].equals(upper[i])) {
          changed = true;
        }
      }
      for (int i = 0; i < lower.length; i++) {
        Type substituted = substituteTypeVariablesByName(lower[i], byName, mergedMethodVars);
        newLower[i] = substituted instanceof WildcardType ? lower[i] : substituted;
        if (!newLower[i].equals(lower[i])) {
          changed = true;
        }
      }
      return changed ? new SimpleWildcardType(newUpper, newLower) : wt;
    }
    if (type instanceof GenericArrayType) {
      GenericArrayType gat = (GenericArrayType) type;
      Type comp = gat.getGenericComponentType();
      Type newComp = substituteTypeVariablesByName(comp, byName, mergedMethodVars);
      if (newComp.equals(comp)) {
        return gat;
      }
      if (newComp instanceof Class<?>) {
        return Array.newInstance((Class<?>) newComp, 0).getClass();
      }
      return new SimpleGenericArrayType(newComp);
    }
    return type;
  }

  private static boolean hasOnlyObjectBound(TypeVariable<?> tv) {
    Type[] bounds = tv.getBounds();
    return bounds.length == 0 || (bounds.length == 1 && bounds[0].equals(Object.class));
  }

  @Nullable
  private static Type arrayComponentType(Type type) {
    if (type instanceof GenericArrayType) {
      return ((GenericArrayType) type).getGenericComponentType();
    }
    if (type instanceof Class<?> && ((Class<?>) type).isArray()) {
      return ((Class<?>) type).getComponentType();
    }
    return null;
  }

  private static boolean isPrimitiveClass(Type type) {
    return type instanceof Class<?> && ((Class<?>) type).isPrimitive();
  }

  private static Class<?> rawClass(Type type) {
    if (type instanceof Class<?>) {
      return (Class<?>) type;
    }
    if (type instanceof ParameterizedType) {
      return (Class<?>) ((ParameterizedType) type).getRawType();
    }
    if (type instanceof GenericArrayType) {
      Class<?> compRaw = rawClass(((GenericArrayType) type).getGenericComponentType());
      return Array.newInstance(compRaw, 0).getClass();
    }
    if (type instanceof TypeVariable<?>) {
      Type[] bounds = ((TypeVariable<?>) type).getBounds();
      return bounds.length == 0 ? Object.class : rawClass(bounds[0]);
    }
    if (type instanceof WildcardType) {
      Type[] upper = ((WildcardType) type).getUpperBounds();
      return upper.length == 0 ? Object.class : rawClass(upper[0]);
    }
    return Object.class;
  }

  private static final class ConstraintEnv {
    final Map<TypeVariable<?>, Type> bindings = new HashMap<>();
    final Map<TypeVariable<?>, List<Type>> extraUpperBounds = new HashMap<>();
    final Map<TypeVariable<?>, List<Type>> extraLowerBounds = new HashMap<>();
    final Set<TypeVariable<?>> trackedVars = new LinkedHashSet<>();

    static final class Snapshot {
      final Map<TypeVariable<?>, Type> bindings;
      final Map<TypeVariable<?>, List<Type>> extraUpperBounds;
      final Map<TypeVariable<?>, List<Type>> extraLowerBounds;
      final Set<TypeVariable<?>> trackedVars;

      Snapshot(
          Map<TypeVariable<?>, Type> bindings,
          Map<TypeVariable<?>, List<Type>> extraUpperBounds,
          Map<TypeVariable<?>, List<Type>> extraLowerBounds,
          Set<TypeVariable<?>> trackedVars) {
        this.bindings = bindings;
        this.extraUpperBounds = extraUpperBounds;
        this.extraLowerBounds = extraLowerBounds;
        this.trackedVars = trackedVars;
      }
    }

    Snapshot snapshot() {
      Map<TypeVariable<?>, List<Type>> upperCopy = new HashMap<>();
      for (Map.Entry<TypeVariable<?>, List<Type>> e : extraUpperBounds.entrySet()) {
        upperCopy.put(e.getKey(), new ArrayList<>(e.getValue()));
      }
      Map<TypeVariable<?>, List<Type>> lowerCopy = new HashMap<>();
      for (Map.Entry<TypeVariable<?>, List<Type>> e : extraLowerBounds.entrySet()) {
        lowerCopy.put(e.getKey(), new ArrayList<>(e.getValue()));
      }
      return new Snapshot(
          new HashMap<>(bindings), upperCopy, lowerCopy, new LinkedHashSet<>(trackedVars));
    }

    void restore(Snapshot snap) {
      bindings.clear();
      bindings.putAll(snap.bindings);
      extraUpperBounds.clear();
      extraUpperBounds.putAll(snap.extraUpperBounds);
      extraLowerBounds.clear();
      extraLowerBounds.putAll(snap.extraLowerBounds);
      trackedVars.clear();
      trackedVars.addAll(snap.trackedVars);
    }

    Type deref(Type type) {
      Type cur = type;
      Set<TypeVariable<?>> seen = null;
      while (cur instanceof TypeVariable<?>) {
        Type next = bindings.get(cur);
        if (next == null) {
          return cur;
        }
        if (seen == null) {
          seen = new HashSet<>();
        }
        if (!seen.add((TypeVariable<?>) cur)) {
          return cur;
        }
        cur = next;
      }
      return cur;
    }

    Type applyBindings(Type type) {
      if (bindings.isEmpty()) {
        return type;
      }
      return applyBindingsInternal(type, new HashSet<>());
    }

    private Type applyBindingsInternal(Type type, Set<TypeVariable<?>> expanding) {
      if (type instanceof TypeVariable<?>) {
        TypeVariable<?> tv = (TypeVariable<?>) type;
        Type mapped = bindings.get(tv);
        if (mapped == null || !expanding.add(tv)) {
          return tv;
        }
        try {
          return applyBindingsInternal(mapped, expanding);
        } finally {
          expanding.remove(tv);
        }
      }
      if (type instanceof ParameterizedType) {
        ParameterizedType pt = (ParameterizedType) type;
        Type owner = pt.getOwnerType();
        Type newOwner = owner == null ? null : applyBindingsInternal(owner, expanding);
        Type[] args = pt.getActualTypeArguments();
        Type[] newArgs = new Type[args.length];
        boolean changed = !Objects.equals(owner, newOwner);
        for (int i = 0; i < args.length; i++) {
          newArgs[i] = applyBindingsInternal(args[i], expanding);
          if (!newArgs[i].equals(args[i])) {
            changed = true;
          }
        }
        return changed ? new SimpleParameterizedType(newOwner, pt.getRawType(), newArgs) : pt;
      }
      if (type instanceof WildcardType) {
        WildcardType wt = (WildcardType) type;
        Type[] upper = wt.getUpperBounds();
        Type[] lower = wt.getLowerBounds();
        Type[] newUpper = new Type[upper.length];
        Type[] newLower = new Type[lower.length];
        boolean changed = false;
        for (int i = 0; i < upper.length; i++) {
          Type subst = applyBindingsInternal(upper[i], expanding);
          newUpper[i] = subst instanceof WildcardType ? upper[i] : subst;
          if (!newUpper[i].equals(upper[i])) {
            changed = true;
          }
        }
        for (int i = 0; i < lower.length; i++) {
          Type subst = applyBindingsInternal(lower[i], expanding);
          newLower[i] = subst instanceof WildcardType ? lower[i] : subst;
          if (!newLower[i].equals(lower[i])) {
            changed = true;
          }
        }
        return changed ? new SimpleWildcardType(newUpper, newLower) : wt;
      }
      if (type instanceof GenericArrayType) {
        GenericArrayType gat = (GenericArrayType) type;
        Type comp = gat.getGenericComponentType();
        Type newComp = applyBindingsInternal(comp, expanding);
        if (newComp.equals(comp)) {
          return gat;
        }
        if (newComp instanceof Class<?>) {
          return Array.newInstance((Class<?>) newComp, 0).getClass();
        }
        return new SimpleGenericArrayType(newComp);
      }
      return type;
    }

    void bind(TypeVariable<?> tv, Type target) {
      bindings.put(tv, target);
      extraUpperBounds.remove(tv);
      extraLowerBounds.remove(tv);
    }

    boolean hasExtraBounds(TypeVariable<?> tv) {
      List<Type> up = extraUpperBounds.get(tv);
      if (up != null && !up.isEmpty()) {
        return true;
      }
      List<Type> low = extraLowerBounds.get(tv);
      return low != null && !low.isEmpty();
    }

    boolean addExtraUpperBound(TypeVariable<?> tv, Type upper) {
      trackedVars.add(tv);
      if (upper instanceof TypeVariable<?>) {
        trackedVars.add((TypeVariable<?>) upper);
      }
      for (Type declared : tv.getBounds()) {
        if (declared.equals(upper)) {
          return false;
        }
      }
      List<Type> list = extraUpperBounds.computeIfAbsent(tv, k -> new ArrayList<>());
      for (Type existing : list) {
        if (existing.equals(upper)) {
          return false;
        }
      }
      list.add(upper);
      return true;
    }

    boolean addExtraLowerBound(TypeVariable<?> tv, Type lower) {
      trackedVars.add(tv);
      if (lower instanceof TypeVariable<?>) {
        trackedVars.add((TypeVariable<?>) lower);
      }
      for (Type declared : lowerBoundsOf(tv)) {
        if (declared.equals(lower)) {
          return false;
        }
      }
      List<Type> list = extraLowerBounds.computeIfAbsent(tv, k -> new ArrayList<>());
      for (Type existing : list) {
        if (existing.equals(lower)) {
          return false;
        }
      }
      list.add(lower);
      return true;
    }

    List<Type> rawUpperBounds(TypeVariable<?> tv) {
      List<Type> out = new ArrayList<>();
      for (Type b : tv.getBounds()) {
        out.add(b);
      }
      List<Type> extra = extraUpperBounds.get(tv);
      if (extra != null) {
        out.addAll(extra);
      }
      return out;
    }

    List<Type> rawLowerBounds(TypeVariable<?> tv) {
      List<Type> out = new ArrayList<>();
      for (Type b : lowerBoundsOf(tv)) {
        out.add(b);
      }
      List<Type> extra = extraLowerBounds.get(tv);
      if (extra != null) {
        out.addAll(extra);
      }
      return out;
    }

    List<Type> effectiveUpperBounds(TypeVariable<?> tv) {
      List<Type> out = new ArrayList<>();
      for (Type b : tv.getBounds()) {
        Type subst = applyBindings(b);
        if (!out.contains(subst)) {
          out.add(subst);
        }
      }
      List<Type> extra = extraUpperBounds.get(tv);
      if (extra != null) {
        for (Type b : extra) {
          Type subst = applyBindings(b);
          if (!out.contains(subst)) {
            out.add(subst);
          }
        }
      }
      return out;
    }

    List<Type> effectiveLowerBounds(TypeVariable<?> tv) {
      List<Type> out = new ArrayList<>();
      for (Type b : lowerBoundsOf(tv)) {
        Type subst = applyBindings(b);
        if (!out.contains(subst)) {
          out.add(subst);
        }
      }
      List<Type> extra = extraLowerBounds.get(tv);
      if (extra != null) {
        for (Type b : extra) {
          Type subst = applyBindings(b);
          if (!out.contains(subst)) {
            out.add(subst);
          }
        }
      }
      return out;
    }
  }

  private static final class TypePair {
    final Type left;
    final Type right;

    TypePair(Type left, Type right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
      if (!(obj instanceof TypePair)) {
        return false;
      }
      TypePair other = (TypePair) obj;
      return left.equals(other.left) && right.equals(other.right);
    }

    @Override
    public int hashCode() {
      return Objects.hash(left, right);
    }
  }

  private static final class SimpleParameterizedType implements ParameterizedType {
    @Nullable private final Type ownerType;
    private final Type rawType;
    private final Type[] actualTypeArguments;

    SimpleParameterizedType(@Nullable Type ownerType, Type rawType, Type[] actualTypeArguments) {
      this.ownerType = ownerType;
      this.rawType = rawType;
      this.actualTypeArguments = actualTypeArguments.clone();
    }

    @Override
    public Type[] getActualTypeArguments() {
      return actualTypeArguments.clone();
    }

    @Override
    public Type getRawType() {
      return rawType;
    }

    @Override
    @Nullable
    public Type getOwnerType() {
      return ownerType;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
      if (!(obj instanceof ParameterizedType)) {
        return false;
      }
      ParameterizedType other = (ParameterizedType) obj;
      return Objects.equals(ownerType, other.getOwnerType())
          && Objects.equals(rawType, other.getRawType())
          && Arrays.equals(actualTypeArguments, other.getActualTypeArguments());
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(actualTypeArguments)
          ^ Objects.hashCode(ownerType)
          ^ Objects.hashCode(rawType);
    }

    @Override
    public String toString() {
      StringBuilder sb = new StringBuilder();
      if (ownerType != null) {
        sb.append(ownerType.getTypeName()).append('$');
        if (rawType instanceof Class<?>) {
          sb.append(((Class<?>) rawType).getSimpleName());
        } else {
          sb.append(rawType.getTypeName());
        }
      } else {
        sb.append(rawType.getTypeName());
      }
      if (actualTypeArguments.length > 0) {
        sb.append('<');
        for (int i = 0; i < actualTypeArguments.length; i++) {
          if (i > 0) {
            sb.append(", ");
          }
          sb.append(actualTypeArguments[i].getTypeName());
        }
        sb.append('>');
      }
      return sb.toString();
    }
  }

  private static final class SimpleWildcardType implements WildcardType {
    private final Type[] upperBounds;
    private final Type[] lowerBounds;

    SimpleWildcardType(Type[] upperBounds, Type[] lowerBounds) {
      this.upperBounds = upperBounds.clone();
      this.lowerBounds = lowerBounds.clone();
    }

    @Override
    public Type[] getUpperBounds() {
      return upperBounds.clone();
    }

    @Override
    public Type[] getLowerBounds() {
      return lowerBounds.clone();
    }

    @Override
    public boolean equals(@Nullable Object obj) {
      if (!(obj instanceof WildcardType)) {
        return false;
      }
      WildcardType other = (WildcardType) obj;
      return Arrays.equals(lowerBounds, other.getLowerBounds())
          && Arrays.equals(upperBounds, other.getUpperBounds());
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(lowerBounds) ^ Arrays.hashCode(upperBounds);
    }
  }

  private static final class SimpleGenericArrayType implements GenericArrayType {
    private final Type componentType;

    SimpleGenericArrayType(Type componentType) {
      this.componentType = componentType;
    }

    @Override
    public Type getGenericComponentType() {
      return componentType;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
      if (!(obj instanceof GenericArrayType)) {
        return false;
      }
      return Objects.equals(componentType, ((GenericArrayType) obj).getGenericComponentType());
    }

    @Override
    public int hashCode() {
      return Objects.hashCode(componentType);
    }
  }

  private static final class CapturedTypeVariable implements TypeVariable<Class<?>> {
    private static final Annotation[] EMPTY_ANNOTATIONS = new Annotation[0];
    private static final AnnotatedType[] EMPTY_ANNOTATED_TYPES = new AnnotatedType[0];

    private final String name;
    private Type[] upperBounds = OBJECT_BOUND;
    private Type[] lowerBounds = EMPTY_TYPES;

    CapturedTypeVariable(String name) {
      this.name = name;
    }

    void initBounds(Type[] upperBounds, Type[] lowerBounds) {
      this.upperBounds = upperBounds.clone();
      this.lowerBounds = lowerBounds.clone();
    }

    Type[] getLowerBounds() {
      return lowerBounds.clone();
    }

    @Override
    public Type[] getBounds() {
      return upperBounds.clone();
    }

    @Override
    public Class<?> getGenericDeclaration() {
      return GenericSubtypeMatcher.class;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public AnnotatedType[] getAnnotatedBounds() {
      return EMPTY_ANNOTATED_TYPES;
    }

    @Override
    @Nullable
    public <T extends Annotation> T getAnnotation(Class<T> annotationClass) {
      return null;
    }

    @Override
    public Annotation[] getAnnotations() {
      return EMPTY_ANNOTATIONS;
    }

    @Override
    public Annotation[] getDeclaredAnnotations() {
      return EMPTY_ANNOTATIONS;
    }

    @Override
    public String toString() {
      return name;
    }
  }
}
