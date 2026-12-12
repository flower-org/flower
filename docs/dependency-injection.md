# Flower Dependency Injection

Status: **implemented**. Annotations are in `com.flower.anno.di`; `Init` is `com.flower.anno.flow.Init`;
`PresetInjectedFields` is `com.flower.conf.PresetInjectedFields`.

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

flower.registerDependencyInjectionProfile(KucoinDeps.class, new RealKucoinDeps());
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
| `INITIALIZED` | Set by a field initializer or every constructor. Formerly `initialized = true`. |
| `INJECTED` | Set by DI when the Flow (or EventProfile state) is created. |

`INITIALIZED` and `INJECTED` fields are both treated as initialized by Flower's null-safety check, and both are
verified non-null when the Flow is created. Neither can be `@Nullable`.

This is a breaking change: every `@State(initialized = true)` becomes `@State(init = Init.INITIALIZED)`.

An `INJECTED` field can't be `static`, `final` (the engine sets it), or of a primitive type (it would never look
unset, see [Preset injected fields](#preset-injected-fields)): use the boxed type. Getters can still return
primitives: a primitive getter provides its boxed type, so `boolean isEnabled()` and `int getMaxRetries()` fill
`Boolean enabled` and `Integer maxRetries` fields, or fields of the boxed type's supertypes (`Number`,
`Serializable`, `Object`). DI profile interfaces needn't box their return types. No other conversions apply: an
`int` getter doesn't fill a `Long` field.

## DI profiles

A DI profile is a class or interface annotated with `@DependencyInjectionProfile`. Its providers are methods
annotated with `@DependencyInjectionState`, which must be:

- non-static, non-private, non-generic, with no parameters and a non-void return type;
- not `@Nullable` (registration error). Optional dependencies are modeled with a no-op implementation or
  `Optional<T>`;
- thread-safe: one instance serves all Flows, concurrently;
- returning dependencies managed outside the Flow (created, shared and closed by the application), never
  acquiring per-Flow resources that need cleanup, see [Failures](#failures-and-retries).

Getters may be declared in supertypes of the profile type; their return types are resolved against it: e.g. a
getter `C getClient()` of `interface ClientSupplier<C>` returns `KucoinClient` for `interface KucoinDeps extends
ClientSupplier<KucoinClient>`. A profile type can't be generic, and a getter whose return type still has a type
variable after that is an error. Two getters providing the same name in one profile are an error.

Getters follow Java's override rules (JLS 8.4.8), not the order supertypes are declared or visited in. A getter's
declarations are those that override each other: a package-private method is only overridden in its own package,
so an unrelated method of the same name in another package is a different getter. Overriding is evaluated from the
profile type, so in `class Profile extends Implementation implements Contract`, `Implementation`'s public `value()`
overrides `Contract.value()`, even though `Implementation` doesn't implement `Contract`.

- a getter is a provider if any of its declarations in the profile type or its supertypes is annotated;
  overrides needn't repeat `@DependencyInjectionState`. Annotations only on the instance's class are ignored:
  the profile type defines the providers;
- its type is the most specific return type among the declarations no other declaration overrides, e.g. a
  covariant override, or `DI_Client getClient()` over `Object getClient()` inherited from a sibling interface;
- its name comes from the annotated declarations no other annotated one overrides: an annotated override can
  rename it, and sibling interfaces naming the same getter differently are an error;
- no declaration of it may be `@Nullable`, including unannotated overrides and the instance's implementation.

The provided dependency's name is `@DependencyInjectionState(name = ...)` if set, otherwise derived from the
method name: `getKucoinClient()` → `kucoinClient`, `isEnabled()` → `enabled`, `kucoinClient()` →
`kucoinClient`.

## Registration

```java
<P> void registerDependencyInjectionProfile(Class<P> type, P instance);
<P> void registerDependencyInjectionProfile(Class<P> type, P instance, boolean isDefault);
void registerDependencyInjectionProfile(Object instance);
void registerDependencyInjectionProfile(Object instance, boolean isDefault);
```

Named like `registerEventProfile` and the other `register` methods of `FlowerEngine`.

- `type` is the key that `@Inject` refers to, and may be an interface. The single-argument forms use the one
  type annotated with `@DependencyInjectionProfile` in the instance's class hierarchy; if there are none or
  several, registration fails and the explicit-type form must be used.
- One instance per `type` per engine; registering a type twice is an error.
- `isDefault = true` attaches the profile to every Flow and EventProfile, unless disabled with
  `@DisableDefaultDependencyInjection`.
- DI profiles must be registered **before** the Flows and EventProfiles that use them
  (`registerFlow`, `registerFlowWithDependencies`, `registerEventProfile`): their `INJECTED` fields are resolved
  when they're registered, so wiring errors fail fast, at the registration call, not in `initialize()`.
- Registering a DI profile after Flows or EventProfiles re-resolves all of them, since a new default profile
  may collide with their providers. If one fails, the call throws and the profile isn't registered.
- `registerFlowWithDependencies` doesn't discover DI profiles: they're instances, not classes.
- DI profiles can't be registered after `initialize()`, which binds them to Flows once: it fails rather than
  having no effect.
- An abstract Flow's `INJECTED` fields are bound for each concrete child, but their declarations (not `static`,
  `final`, primitive or `@Nullable`) are checked when the abstract Flow is registered.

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

For every `INJECTED` field of a Flow or EventProfile type (including a Flow's inherited ones), by State field
name:

| Situation | Result |
|---|---|
| Exactly one attached profile provides the name | The field is bound to that getter. |
| No attached profile provides it | Registration error. |
| Several attached profiles provide it | Registration error naming the profiles. |
| Getter return type not assignable to the field type | Registration error. |
| Field is static, final, primitive or `@Nullable` | Registration error. |
| Field type has a type variable the concrete Flow doesn't resolve | Registration error. |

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

Assignability uses Flower's `TypeComparator`, so generic type arguments are compared covariantly. It follows
Java subtyping otherwise: a non-generic class to a parameterized supertype (`class Prices implements
Pollable<BigDecimal>` to `Pollable<BigDecimal>`), wildcards (`Class<MyService>` to `Class<?>`, `Predicate<Object>`
to `Predicate<? super Order>`), and arrays (`List<String>[]` to `Object[]` or `Serializable`). A raw type is never
assignable to a parameterized one.

### Generic Flows

An `INJECTED` field's type is resolved against the concrete Flow class before it's checked. E.g. an abstract
`Base<C>` with `@State(init = Init.INJECTED) C client`, and a concrete `Child extends Base<KucoinClient>`: `client`
is checked as a `KucoinClient` for `Child`. If a type variable remains, e.g. a concrete generic Flow `Flow<C>`,
which may run with any `C`, registration fails.

## Injection (at Flow creation)

Injection happens in `FlowCallContext.createFlow`, before `verifyInitializedOnCreation`, for the Flow state
and for each EventProfile state. `createFlow` serves both new and resumed Flows, so resumed Flows are
re-injected. A Flow resumed after `AFTER_FLOW` or `FLOW_EXCEPTION` is already finished: nothing runs, no Flow
instance is created, and the given state is returned as the result as it is, with its `INJECTED` fields not
filled.

For each `INJECTED` field:

1. If the field is already non-null (*preset*, e.g. by a constructor), the engine's `PresetInjectedFields`
   policy decides, see below.
2. Otherwise the bound getter is called on the registered instance, once per field per Flow creation.
3. If the getter throws or returns null, the Flow fails. As with any failure while creating the Flow, the Flow
   future fails and no Events fire.

### Failures and retries

Injection isn't transactional, and a Flow that fails while it's being created gets no cleanup:

- **No rollback.** Fields are injected one by one, the Flow state's first, then each EventProfile state's. If a
  getter fails, the fields injected before it stay set, in the Flow state and in EventProfile states. Retrying
  with the same state object (e.g. `runFlow` or `resume` again) then finds them preset, which fails the Flow
  under the default `PresetInjectedFields.FAIL`. Retry with a fresh state object, or clear the `INJECTED` fields
  first; `PREFER_INJECTED` also re-injects them.
- **No cleanup.** A Flow that fails while it's being created, e.g. because a getter fails, fires no Events, so no
  `FLOW_EXCEPTION` or `AFTER_FLOW` handler runs to release anything. Getters must therefore return dependencies
  managed outside the Flow (clients, repositories, clocks, created and closed by the application), never acquire
  per-Flow resources that need cleanup (connections, files, locks): those would leak. Also, a Flow resumed after
  `AFTER_FLOW` or `FLOW_EXCEPTION` isn't injected at all, see above.

### Preset injected fields

```java
void setPresetInjectedFields(PresetInjectedFields policy);
PresetInjectedFields getPresetInjectedFields();
```

| `PresetInjectedFields` | A preset `INJECTED` field |
|---|---|
| `FAIL` (default) | Fails the Flow. |
| `PREFER_PRESET` | Is kept; the getter isn't called for it. |
| `PREFER_INJECTED` | Is overwritten with the getter's value. |

Like `setUnattachedEventProfileStates`, it can be changed at any time and applies to Flows created afterwards,
new or resumed. With `FAIL`, tests replace a dependency by registering a different DI profile instance; with
`PREFER_PRESET`, also by presetting the field.

## Using injected fields

`INJECTED` fields are read-only:

- usable as `@In` (Step / Transit Functions, and Event Functions for their EventProfile's own fields), and as
  `@InFromFlow` (Event Functions, for the Flow's fields);
- not usable as `@Out` / `@InOut` / `returnTo`, as with `final` fields (an error in `initialize()`), though the
  field isn't `final` (the engine must write it).

## Persistence

Injected dependencies are resources, not state, so they're never saved; a resumed Flow gets them from DI again:

- `INJECTED` fields can't be persisted: marking one with `@Persist`, or listing it in `@Persistent(persist)`,
  is an error of the persistence annotations (`PersistentStateMapping`), like the other invalid ones.
- When a Flow is restored, its `INJECTED` fields are left null, and DI fills them in `createFlow`, as for a new
  Flow.
- A custom `StateSerializer` must also leave them null. Otherwise they're preset fields, subject to the
  `PresetInjectedFields` policy (with the default, `FAIL`, the resumed Flow fails).

## Mermaid diagrams

`Flower.buildMermaidGraph(flowType)` builds the diagram with a temporary engine that never runs Flows, so it
doesn't bind `INJECTED` fields to DI profiles: it works for Flows using DI with no setup. The diagram's engine
still checks everything else, e.g. that `INJECTED` fields aren't written with `@Out`.

## Not in v1

- `@Nullable` getters and `@Nullable INJECTED` fields.
- Field-level qualifiers for collisions or renaming.
- Calling getters more than once per Flow (e.g. on every Step).

## Non-goals

- Injection into function parameters directly, without a State field. Every value a function reads is a
  declared State field of its Flow, so where it comes from can be traced; parameter injection would hide that.
