# Flower Dependency Injection (design)

Status: **proposed**, not implemented.

Dependency Injection (DI) gives Flows and EventProfiles access to shared, engine-wide objects (API clients,
repositories, clocks, ...) without passing them through Flow constructors or persisting them.

DI profiles look like EventProfiles, with one key difference: an EventProfile is a *class* whose state is
created fresh for every Flow, while a DI profile is a single *instance*, registered with the engine and shared
by all Flows. A Flow declares the profile *type* it needs (often an interface); the engine is given the
instance. So production code registers a real implementation and tests register a mock, with no change to the
Flow.

## Overview

```java
@DependencyInjectionProfile
public interface KucoinDeps {
  @DependencyInjectionState KucoinClient getKucoinClient();
}

public class RealKucoinDeps implements KucoinDeps {
  private final KucoinClient client = ...;
  @Override public KucoinClient getKucoinClient() { return client; }
}

@FlowType(firstStep = "PLACE_ORDER")
@Inject(KucoinDeps.class)
public class SellDownFlow {
  @State(init = Init.INJECTED) KucoinClient kucoinClient;   // filled by the engine
  ...
  @StepFunction
  static ... placeOrder(@In KucoinClient kucoinClient, ...) { ... }   // read like any State field
}

flower.addDependencyInjectionProfile(KucoinDeps.class, new RealKucoinDeps());
flower.registerFlowWithDependencies(SellDownFlow.class);
```

## Annotations

| Annotation | Target | Meaning |
|---|---|---|
| `@DependencyInjectionProfile` | class or interface | Marks a DI profile type. |
| `@DependencyInjectionState` | method of a DI profile | Marks a getter that provides a dependency. |
| `@Inject(Class<?>[] value)` | Flow or EventProfile type | Attaches DI profiles, like `@EventProfiles`. |
| `@DisableDefaultDependencyInjection(Class<?>[] value, boolean all)` | Flow or EventProfile type | Detaches default DI profiles, like `@DisableDefaultEventProfiles`. |
| `@State(init = Init.INJECTED)` | State field | The field is filled by DI. |

### `@State(init = ...)`

`boolean initialized()` on `@State` is replaced with an enum, since the modes are mutually exclusive:

| `Init` | Meaning |
|---|---|
| `NONE` (default) | No guarantee; the field may be null until a Step sets it. |
| `INITIALIZED` | Set by a field initializer or every constructor. Today's `initialized = true`. |
| `INJECTED` | Set by DI when the Flow (or EventProfile state) is created. |

`INITIALIZED` and `INJECTED` fields are both treated as initialized by Flower's null-safety check, and both are
verified non-null when the Flow is created. Neither can be `@Nullable`.

This is a breaking change: every `@State(initialized = true)` becomes `@State(init = Init.INITIALIZED)`.

## DI profiles

A DI profile is a class or interface annotated with `@DependencyInjectionProfile`. Its providers are methods
annotated with `@DependencyInjectionState`, which must be:

- non-static, with no parameters and a non-void return type;
- not `@Nullable` (registration error). Optional dependencies are modeled with a no-op implementation or
  `Optional<T>`;
- thread-safe: one instance serves all Flows, concurrently.

The provided dependency's name is `@DependencyInjectionState(name = ...)` if set, otherwise derived from the
method name: `getKucoinClient()` → `kucoinClient`, `isEnabled()` → `enabled`, `kucoinClient()` →
`kucoinClient`.

## Registration

```java
<P> void addDependencyInjectionProfile(Class<P> type, P instance);
<P> void addDependencyInjectionProfile(Class<P> type, P instance, boolean isDefault);
void addDependencyInjectionProfile(Object instance);
void addDependencyInjectionProfile(Object instance, boolean isDefault);
```

- `type` is the key that `@Inject` refers to, and may be an interface. The single-argument forms use the one
  type annotated with `@DependencyInjectionProfile` in the instance's class hierarchy; if there are none or
  several, registration fails and the explicit-type form must be used.
- One instance per `type` per engine; registering a type twice is an error.
- `isDefault = true` attaches the profile to every Flow and EventProfile, unless disabled with
  `@DisableDefaultDependencyInjection`.
- DI profiles must be registered **before** the Flows and EventProfiles that use them
  (`registerFlowWithDependencies`), so wiring errors are reported at registration.

## Which DI profiles apply

The same rules as EventProfiles:

- A Flow's DI profiles are the defaults, minus `@DisableDefaultDependencyInjection` (`value`, or `all = true`),
  plus its `@Inject`. Disabling a profile that isn't a default of the engine has no effect; listing a type
  that isn't a `@DependencyInjectionProfile`, listing a profile in both annotations, or setting both or
  neither of `value` and `all`, is a registration error.
- `@Inject` and `@DisableDefaultDependencyInjection` are not inherited, the same as `@EventProfiles` /
  `@DisableDefaultEventProfiles`: a child Flow (`@FlowType(extendz)`) gets only the defaults and what it declares
  itself. A child inherits its parent's `INJECTED` fields, so if it doesn't repeat the parent's `@Inject`,
  those fields have no provider and registration fails: forgetting it is never silent. An abstract Flow, which
  never runs, can't have either annotation, and gets no DI profiles, not even defaults; its `INJECTED` fields
  are resolved for each concrete child.
- An EventProfile is resolved independently: it sees its own `@Inject` plus the defaults, **not** the DI
  profiles of the Flow it is attached to.

## Resolution (at registration)

For every `INJECTED` field of a Flow or EventProfile type, by State field name:

| Situation | Result |
|---|---|
| Exactly one attached profile provides the name | The field is bound to that getter. |
| No attached profile provides it | Registration error. |
| Several attached profiles provide it | Registration error naming the profiles. |
| Getter return type not assignable to the field type | Registration error. |
| Field is static | Registration error. |

Collisions are only checked for names a type actually injects: two profiles may both provide `client` as long
as no attached type has an `INJECTED` field named `client`. A real collision is resolved by attaching a
wrapper profile instead of the colliding ones:

```java
public class TradingDeps implements ... {
  private final KucoinDeps kucoin;
  private final BinanceDeps binance;
  public TradingDeps(KucoinDeps kucoin, BinanceDeps binance) { ... }

  @DependencyInjectionState KucoinClient getKucoinClient() { return kucoin.getClient(); }
  @DependencyInjectionState BinanceClient getBinanceClient() { return binance.getClient(); }
}
```

This also covers renaming. Profile order in `@Inject` never decides a winner. A field-level qualifier
(e.g. `@InjectFrom(profile, name)`) may be added later without breaking anything.

Assignability uses Flower's `TypeComparator`, so generic type arguments are compared covariantly.

## Injection (at Flow creation)

Injection happens in `FlowCallContext.createFlow`, before `verifyInitializedOnCreation`, for the Flow state
and for each EventProfile state. `createFlow` serves both new and resumed Flows, so resumed Flows are
re-injected.

For each `INJECTED` field:

1. If the field is already non-null, the Flow fails: injected fields must be left to DI, e.g. not set by a
   constructor. Tests replace a dependency by registering a different DI profile instance.
2. The bound getter is called on the registered instance, once per field per Flow creation.
3. If the getter throws or returns null, the Flow fails. As with any failure while creating the Flow, the Flow
   future fails and no Events fire.

## Using injected fields

`INJECTED` fields are read-only:

- usable as `@In` (Step / Transit Functions), and as `@InFromFlow` (Event Functions);
- not usable as `@Out` / `@InOut`, as with `isConst` fields, though the field isn't `final` (the engine must
  write it).

## Persistence

Injected dependencies are resources, not state:

- `@Persist` on an `INJECTED` field (or listing it in `@Persistent(persist)`) is rejected by the persistence
  layer. A restored non-null value would otherwise fail the "already set" check.
- On resume the field is null after restore, and DI fills it again in `createFlow`.

## Not in v1

- `@Nullable` getters and `@Nullable INJECTED` fields.
- Field-level qualifiers for collisions or renaming.
- Calling getters more than once per Flow (e.g. on every Step).
- Injection into function parameters directly, without a State field.

## Open questions

- Generic Flows: how to check an `INJECTED` field whose type mentions a Flow type variable.
- Naming of the `Init` enum and of `addDependencyInjectionProfile` vs the existing `registerEventProfile`.
