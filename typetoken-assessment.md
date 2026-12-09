# Guava TypeToken in flower: assessment (2026-12-08)

## parameters/comparison (~1100 lines): worth doing
- TypeToken.isSubtypeOf can replace ParameterizedTypeComparator + GenericTypeInfo (hand-walked hierarchy,
  argument remapping; no WildcardType support today). wrap() replaces the primitive/wrapper table.
- ~250-450 lines removable. Flower policy stays: In = field <: param, Out = param <: field; Flow type
  variables through extendz; exact equals() for fixed-type params (ParameterCreator.validateFixedTypeParameter).
- Behavior change: nested type args are compared covariantly today (List<Integer> accepted as List<Number>);
  TypeToken is invariant (needs ? extends). Fixes unsoundness, may reject Flows that pass today.
- Steps: (1) TypeComparator raw/parameterized branches -> TypeToken, keep TypeVariable contexts, run
  TypeComparatorTest + PoplavokUI compile; (2) TypeToken helper for getInnerType wrapper unwrapping;
  (3) TypeResolver.where(formal, actual) for extendz substitution (FlowGenericParametersRecord/FlowTypeRecord);
  (4) delete GenericTypeInfo + manual remapping.

## GenericSubtypeMatcher (2712 lines): mostly not replaceable
- Core is a constraint solver: free-variable unification on both sides, lower/upper bound propagation,
  F-bounded joins, capture/freshening, canonical memoization keys. TypeToken only resolves against concrete types.
- ~100-250 lines at most (supertype traversal 1899-2189, rawClass 2211-2231), high risk; only small wins:
  TypeToken fast path for fully concrete types, getRawType.
