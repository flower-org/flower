# Flower Dependency Injection

Status: **implemented**. Annotations are in `com.flower.anno.di`; `Init` is `com.flower.anno.flow.Init`;
`PresetInjectedFields` is `com.flower.conf.PresetInjectedFields`.

Dependency Injection (DI) gives Flows and EventProfiles access to shared, engine-wide objects (API clients,
repositories, clocks, ...) without passing them through Flow constructors or persisting them.

DI profiles look like EventProfiles, with one key difference: an EventProfile is a *class* whose state is
created fresh for every Flow, while a DI profile is a single *instance*, registered with the engine and shared
by all Flows. A FlowType declares the profile *type* it needs (often an interface); the engine is given the
instance. So production code registers a real implementation and tests register a mock, with no change to the
Flow.

## Quick start

This complete example injects a shared JDK `Clock`, reads it in a Step, and returns the timestamp as ordinary
Flow state. Save it as `DependencyInjectionExample.java` in a project using Flower. Compile Flower Functions
with `-parameters`, as usual, so parameter names can be matched to State fields.

```java
import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.anno.di.Inject;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.time.Clock;

public class DependencyInjectionExample {
  @DependencyInjectionProfile
  public interface ClockDeps {
    @DependencyInjectionState Clock getClock();
  }

  @FlowType(firstStep = "readTime")
  @Inject(ClockDeps.class)
  public static class TimestampFlow {
    @State(init = Init.INJECTED) Clock clock;
    @State long timeMillis;

    @SimpleStepFunction
    static Transition readTime(
        @In Clock clock, @Out OutPrm<Long> timeMillis, @Terminal Transition end) {
      timeMillis.setOutValue(clock.millis());
      return end;
    }
  }

  public static void main(String[] args) throws Exception {
    Flower flower = new Flower();
    try {
      Clock clock = Clock.systemUTC();
      flower.registerDependencyInjectionProfile(ClockDeps.class, () -> clock);
      flower.registerFlowWithDependencies(TimestampFlow.class);
      flower.initialize();

      TimestampFlow result =
          flower.getFlowExec(TimestampFlow.class).runFlow(new TimestampFlow()).getFuture().get();
      System.out.println(result.timeMillis);
    } finally {
      flower.shutdownScheduler();
    }
  }
}
```

The order matters: register DI instances, register the FlowTypes and EventProfiles using them, then initialize
the engine. Registration checks the wiring without calling getters; getters run when a Flow is started or
resumed. `new TimestampFlow()` alone doesn't inject anything.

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

This is a breaking change: every `@State(initialized = true)` becomes `@State(init = Init.INITIALIZED)`
(import `com.flower.anno.flow.Init`); remove an explicit `initialized = false`, or replace it with
`init = Init.NONE`. A plain `@State` is unchanged. `INITIALIZED` doesn't change a field's existing write
restrictions (e.g. a `final` field stays read-only); `INJECTED` adds the DI read-only restriction.

An `INJECTED` field can't be `static`, `final` (the engine sets it), or of a primitive type (it would never look
unset, see [Preset injected fields](#preset-injected-fields)): use the boxed type. Getters can still return
primitives: a primitive getter provides its boxed type, so `boolean isEnabled()` and `int getMaxRetries()` fill
`Boolean enabled` and `Integer maxRetries` fields, or fields of the boxed type's supertypes (`Number`,
`Serializable`, `Object`). DI profile interfaces needn't box their return types. No other conversions apply: an
`int` getter doesn't fill a `Long` field.

Static nullness checkers such as Uber NullAway see an `INJECTED` field as non-`@Nullable` yet uninitialized in
constructors. Under NullAway, annotate the field or class with `@SuppressWarnings("NullAway.Init")` to acknowledge
deferred engine initialization. Flower rejects `@Nullable` on injected fields. Constructor-set values are allowed only
with a suitable [preset policy](#preset-injected-fields); don't add a dummy initializer just to silence the
checker.

## DI profiles

A DI profile is a class or interface annotated with `@DependencyInjectionProfile`. Its providers are methods
annotated with `@DependencyInjectionState`, which must be:

- non-static, non-private, non-generic, with no parameters and a non-void return type;
- not `@Nullable` (registration error). Optional dependencies are modeled with a no-op implementation or
  `Optional<T>`;
- thread-safe: one instance serves all Flows, concurrently;
- cheap and non-blocking: getters run synchronously during Flow creation, which may be on the caller's
  thread or a scheduler thread; create clients ahead of time rather than doing I/O in a getter;
- returning dependencies managed outside the Flow (created, shared and closed by the application), never
  acquiring per-Flow resources that need cleanup, see [Failures](#failures-and-retries).

Flower doesn't construct DI profile instances, close them or their dependencies, or cache getter results
across injections. A profile can return the same object to every Flow, as in the quick start. Shared objects
must themselves support concurrent use; serial execution of one Flow doesn't serialize access from other Flows.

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
`kucoinClient`. Acronyms keep their capitalization: `getURL()` provides `URL`.

### State names and aliases

Names match the logical `@State` name, not necessarily the Java field name. For example, a getter
`@DependencyInjectionState(name = "serviceClock") Clock getClock()` fills this field:

```java
@State(name = "serviceClock", init = Init.INJECTED) Clock clock;
```

A Function reads that field with `@In(from = "serviceClock") Clock clock`. Without an explicit `@State(name)`,
the Java field name is used. Two fields in the same class can't share a State name; if either is injected,
the duplicate is rejected at registration. A FlowSubType's State name shadows its FlowSuperType's, as for ordinary
Flow state.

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
- Pass the instance, not only its type: `registerDependencyInjectionProfile(KucoinDeps.class, true)` compiles,
  but it's the `(Object instance, boolean isDefault)` form with the `Class` object as the instance, and fails
  with "must have exactly one @DependencyInjectionProfile type". Use
  `registerDependencyInjectionProfile(KucoinDeps.class, instance, true)`.
- One instance per `type` per engine; registering a type twice is an error.
- `isDefault = true` attaches the profile to every Flow and EventProfile, unless disabled with
  `@DisableDefaultDependencyInjection`, see [Default DI profiles](#default-di-profiles).
- DI profiles must be registered **before** the Flows and EventProfiles that use them
  (`registerFlow`, `registerFlowWithDependencies`, `registerEventProfile`): their `INJECTED` fields are resolved
  when they're registered, so wiring errors fail fast, at the registration call, not in `initialize()`.
- Registering a DI profile after Flows or EventProfiles re-resolves all of them, since a new default profile
  may collide with their providers. If one fails, the call throws: the new profile, defaults and bindings
  aren't committed, and existing registrations remain usable.
- `registerFlowWithDependencies` doesn't discover DI profiles (they're instances, not classes), **and** it
  immediately registers and resolves every transitive Flow (`@FlowType(extendz)`, `@FlowFactory`, `@FlowRepo`)
  and `@EventProfiles` type it discovers — so register all DI profiles used anywhere in that graph first.
- Register all DI profiles before calling `initialize()`. DI registration is frozen when initialization
  starts; there is no profile replacement or hot-rebinding API.
- An abstract FlowType's `INJECTED` fields are bound for each concrete FlowSubType, but their declarations (not
  `static`, `final`, primitive or `@Nullable`) are checked when the abstract FlowType is registered.

## Which DI profiles apply

The same rules as EventProfiles:

- A Flow's DI profiles are the defaults, minus `@DisableDefaultDependencyInjection` (`value`, or `all = true`),
  plus its `@Inject`. Disabling a profile that isn't a default of the engine has no effect; listing a type
  that isn't a `@DependencyInjectionProfile`, listing a profile in both annotations, or setting both or
  neither of `value` and `all`, is a registration error.
- `@Inject` and `@DisableDefaultDependencyInjection` are not inherited, the same as `@EventProfiles` /
  `@DisableDefaultEventProfiles`: a FlowSubType (`@FlowType(extendz)`) gets only the defaults and what it
  declares itself. It inherits its FlowSuperType's `INJECTED` fields and must provide them through its own
  attachments: repeat the FlowSuperType's `@Inject`, attach another suitable profile, or use engine defaults. If
  any inherited field has no provider, registration fails. An abstract FlowType, which never runs, can't have either
  annotation, and gets no DI profiles, not even defaults; its `INJECTED` fields are resolved for each concrete
  FlowSubType.
- An EventProfile is resolved independently: it sees its own `@Inject` plus the defaults, **not** the DI
  profiles of the Flow it is attached to.

### Default DI profiles

A default DI profile is attached to every Flow and EventProfile without `@Inject`, like a default EventProfile.
It suits dependencies most types share (a clock, a metrics registry, an application-wide client). Register it
with `isDefault = true`, e.g. `ClockDeps` from the quick start:

```java
flower.registerDependencyInjectionProfile(ClockDeps.class, () -> clock, true);
```

`TimestampFlow` then no longer needs `@Inject(ClockDeps.class)`: its `clock` field is filled from the default.

- **Scope.** Defaults are per engine. They're attached to every concrete FlowType and every EventProfile, each
  configured separately: disabling a default on a FlowType doesn't disable it for its EventProfiles. Abstract
  FlowTypes get no DI profiles, not even defaults (their `INJECTED` fields are bound for each concrete
  FlowSubType). A FlowSubType gets the defaults like any FlowType, so a default can provide the `INJECTED` fields
  it inherits.
- **Opting out.** `@DisableDefaultDependencyInjection(ClockDeps.class)` detaches the listed defaults from a
  type; `@DisableDefaultDependencyInjection(all = true)` detaches all of them, including ones registered later.
  The type's own `@Inject` still applies. Like `@Inject`, the annotation isn't inherited and isn't allowed on
  abstract FlowTypes. Listing a profile that isn't a default of the engine has no effect; listing a class that isn't
  a `@DependencyInjectionProfile`, listing a profile also in the type's `@Inject`, or setting both or neither of
  `value` and `all`, is a registration error.
- **`@Inject` of a default** is allowed and attaches it once. It keeps the type working if the profile stops
  being registered as a default, e.g. in an engine configured differently.
- **Collisions.** A default counts like any attached profile: if it provides a name that another attached
  profile also provides, and the type injects that name, registration fails. Profile order never decides a
  winner. Disable the default on that type, or use a [wrapper profile](#resolution-at-registration). A default
  that provides names no type injects is harmless, and its getters are never called.
- **Late registration.** Registering a default after Flows or EventProfiles re-resolves all of them. If it
  would break one (typically a collision), the call fails and the default isn't registered; see
  [Registration](#registration).

### Injecting into an EventProfile

An EventProfile declares its own injected fields. Using `ClockDeps` from the quick start, add this nested
class to `DependencyInjectionExample` (with imports from `com.flower.anno.event`):

```java
@EventProfileContainer
@Inject(ClockDeps.class)
public static class AuditProfile {
  @State(init = Init.INJECTED) Clock clock;

  @EventFunction(types = EventType.BEFORE_FLOW, concurrency = Concurrency.BLOCKING)
  static void beforeFlow(@In Clock clock) {
    System.out.println("Flow started at " + clock.instant());
  }
}
```

Add `@EventProfiles(AuditProfile.class)` to `TimestampFlow`. The same
`registerFlowWithDependencies(TimestampFlow.class)` discovers the EventProfile; register `ClockDeps` first.
The Flow and EventProfile get separate state instances/fields, but here both fields refer to the same
shared clock. Injection completes before `BEFORE_FLOW`, so the Event Function can read its clock immediately.

Prefer DI over an EventProfile state factory (`registerEventProfile(type, factory)`) for shared application
dependencies: DI works with `registerFlowWithDependencies` and re-injects states supplied in `FlowResume` or to
`FlowResumer.start` (which
bypass the factory). Reserve state factories for custom state construction or extensions that wire private
runtime objects without exposing a DI profile. If both are used, injection runs
after the factory returns, subject to the same preset policy; `newEventProfileState(type)` only constructs the
state and doesn't inject it.

## Resolution (at registration)

For every `INJECTED` field of a FlowType or EventProfile type (including a FlowType's inherited ones), by State field
name:

| Situation | Result |
|---|---|
| Exactly one attached profile provides the name | The field is bound to that getter. |
| No attached profile provides it | Registration error. |
| Several attached profiles provide it | Registration error naming the profiles. |
| Getter return type not assignable to the field type | Registration error. |
| Field is static, final, primitive or `@Nullable` | Registration error. |
| Field type has a type variable the concrete FlowType doesn't resolve | Registration error. |

Collisions are only checked for names a type actually injects: two profiles may both provide `client` as long
as no attached type has an `INJECTED` field named `client`. A real collision is resolved by attaching a
wrapper profile instead of the colliding ones:

```java
@DependencyInjectionProfile
public class TradingDeps {
  private final KucoinDeps kucoin;
  private final BinanceDeps binance;

  public TradingDeps(KucoinDeps kucoin, BinanceDeps binance) {
    this.kucoin = kucoin;
    this.binance = binance;
  }

  @DependencyInjectionState KucoinClient getKucoinClient() { return kucoin.getClient(); }
  @DependencyInjectionState BinanceClient getBinanceClient() { return binance.getClient(); }
}
```

Here `KucoinDeps` and `BinanceDeps` are application-provided interfaces whose annotated `getClient()` methods
both provide `client`. Register the wrapper instance and attach `@Inject(TradingDeps.class)` instead of the
colliding profiles, and use State fields named `kucoinClient` and `binanceClient`. Disable any colliding defaults
as well. This also covers renaming. Profile order in `@Inject` never decides a winner. Field-level qualifiers
aren't supported.

Assignability uses Flower's `TypeComparator`, so generic type arguments are compared covariantly. It follows
Java subtyping otherwise: a non-generic class to a parameterized supertype (`class Prices implements
Pollable<BigDecimal>` to `Pollable<BigDecimal>`), wildcards (`Class<MyService>` to `Class<?>`, `Predicate<Object>`
to `Predicate<? super Order>`), and arrays (`List<String>[]` to `Object[]` or `Serializable`). A raw type is never
assignable to a parameterized one.

### Generic Flows

An `INJECTED` field's type is resolved against the concrete FlowType before it's checked. E.g. an abstract
`Base<C>` with `@State(init = Init.INJECTED) C client`, and a concrete `Child extends Base<KucoinClient>`: `client`
is checked as a `KucoinClient` for `Child`. If the injected field's type still contains a type variable, e.g.
`C client` in a concrete generic `Flow<C>`, registration fails: that Flow may run with any `C`. Unrelated
A FlowType's type parameters don't prevent injection of fields with fully resolved types.

## Injection (at Flow creation)

Injection happens in `FlowCallContext.createFlow`, before `verifyInitializedOnCreation`, for the Flow state
and for each EventProfile state. `createFlow` serves both new and resumed Flows, so resumed Flows are
re-injected. It runs after Java constructors and field initializers (and any EventProfile state factory):
don't read an injected field from a constructor or initializer.

A Flow resumed after `AFTER_FLOW` or `FLOW_EXCEPTION` is already finished: no execution instance is created,
and no injection or Events run. `AFTER_FLOW` returns the supplied state unchanged; `FLOW_EXCEPTION` produces
a failed future with the supplied exception.

For each `INJECTED` field:

1. If the field is already non-null (*preset*, e.g. by a constructor), the engine's `PresetInjectedFields`
   policy decides, see below.
2. Otherwise the bound getter is called on the registered instance, once per field per Flow creation.
3. If the getter throws or returns null, the Flow fails. As with any failure while creating the Flow, the Flow
   future fails and no Events fire. A thrown getter exception is preserved as the cause.

Injection finishes before the first Event that will run, even when resuming after `BEFORE_FLOW`. Getters aren't
called again on each Step or Step retry. A new `runFlow` / non-terminal `resume` call is a new creation attempt,
so it applies the preset policy and may call them again.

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
new or resumed. The policy is read once at the start of creation and used for both the Flow and all its
EventProfiles: changing it during a getter doesn't change that creation's policy.

All policies still require valid registered providers and compatible field types. `PREFER_PRESET` skips
getter invocation, not registration-time binding; it isn't a way to run an unwired Flow.

### Replacing dependencies in tests

Prefer a fresh engine with a test implementation registered under the same profile type. For the quick start,
replace the clock setup with the following (import `java.time.Instant` and `java.time.ZoneOffset`):

```java
Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
flower.registerDependencyInjectionProfile(ClockDeps.class, () -> clock);
```

The rest of the example is unchanged, and `result.timeMillis` is `0`. Register the test implementation instead
of the production one, not as a second registration of the same profile type.

Alternatively, after registering the normal providers, use
`flower.setPresetInjectedFields(PresetInjectedFields.PREFER_PRESET)` and set `state.clock` before `runFlow`.
The policy applies to every injected field in that engine, including EventProfile fields. With the default
`FAIL`, such a preset field fails the Flow.

## Using injected fields

`INJECTED` fields are read-only:

- usable as `@In` (Step / Transit Functions, Event Functions for their EventProfile's own fields, and Global
  Functions bound via `@StepCall` / `@SimpleStepCall` / `@TransitCall` / `@EventCall`), and as `@InFromFlow`
  (Event Functions, for the Flow's fields; its parameter still needs `@Nullable`);
- not usable as `@Out` / `@InOut` / `returnTo`, including through Global Function calls, as with `final` fields
  (an error in `initialize()`), though the field isn't `final` (the engine must write it).

Global Function containers (`@GlobalFunctionContainer`) are stateless and don't take `@Inject` or `@State`;
Global Functions receive dependencies through their callers' `@In` bindings. Child Flows started via
`@FlowFactory` get their own DI injection when created (from their own `@Inject` and engine defaults, not their
parent Flow's), so parents needn't pass shared dependencies through child Flow constructors.

This protects field references through Flower's parameter bindings, not the contents of the objects they
refer to. Injection doesn't make a mutable dependency immutable or thread-safe.

## Persistence

Injected dependencies are resources, not state, so they're never saved; a resumed Flow gets them from DI again:

- `INJECTED` fields can't be persisted: marking one with `@Persist`, or listing it in `@Persistent(persist)`,
  is an error of the persistence annotations (`PersistentStateMapping`), like the other invalid ones.
- The standard state mapping neither saves nor restores these fields, and doesn't clear preset values.
  Construct restored Flow and EventProfile states with their injected fields null; DI fills them when
  execution resumes.
- With the default policy, custom state-restoration code building instances for `FlowResume` must also leave
  them null (`flower-persistence`'s `StateSerializer` converts `StateRecord` / `FlowCheckpoint` data to and
  from bytes; it doesn't construct Flow or EventProfile instances). A value set by a constructor, state
  factory or custom restoration code is preset, subject to `PresetInjectedFields` (with the default, `FAIL`,
  the resumed Flow fails).
- Register DI instances on every engine that may resume the Flow, before registering its types. A resumed
  Flow uses that engine's providers, not serialized objects from the original engine. Persistence is
  installed on the engine (`FlowerPersistence.install`), so DI is registered on the engine itself.

These rules also apply to injected EventProfile fields. See the
[persistence guide](https://github.com/flower-org/flower-persistence/blob/main/docs/persistence.md).
Core `FlowResume` works independently of persistence and follows the same injection rules.

## Mermaid diagrams

`Flower.buildMermaidGraph(flowType)` builds the diagram with a temporary engine that never runs Flows, so it
doesn't bind `INJECTED` fields to DI profiles: it works for Flows using DI with no setup. The diagram's engine
still checks ordinary Flow structure and field declarations, e.g. that `INJECTED` fields aren't written with
`@Out`. Generating a diagram isn't a substitute for registering DI profiles on the engine that will run the Flow.

## Troubleshooting

DI declaration and wiring errors throw from the registration call. Invalid writes to injected fields are
rejected by `initialize()`. Getter exceptions, null getter results and disallowed preset values instead fail
the future returned by `runFlow` or a non-terminal `resume`; handle that future rather than relying on a
`try` / `catch` around the execution call alone. With `getFuture().get()`, inspect the
`ExecutionException`'s cause for the injection error; if a getter threw, that error retains the original
exception as its cause.

| Symptom | Check |
|---|---|
| Profile isn't registered / field has no provider | Register the DI instance before the Flow or EventProfile; check its own attachments, defaults and logical State name. |
| Several profiles provide a field | Remove or disable colliding attachments, or use a wrapper with distinct provider names. Order doesn't resolve ambiguity. |
| Field type isn't assignable / type variables remain | Match the getter's declared return type to the field; resolve inherited generic fields in a concrete FlowType. Runtime values don't change binding. |
| Field is already set | Leave injected fields null, use a fresh state on retry, or deliberately select a preset policy. |
| Getter fails or returns null | Inspect the Flow future's failure and cause. No cleanup Events run; getters must return externally managed dependencies. |
| `@Out`, `@InOut` or `returnTo` targets an injected field | Read the dependency with `@In`; store mutable Flow data in a separate, non-injected State field. |
| NullAway reports an `INJECTED` field uninitialized | Add `@SuppressWarnings("NullAway.Init")` on the field or class. Don't use `@Nullable`; constructor-set values require a non-default preset policy. |

## Not in v1

- `@Nullable` getters and `@Nullable INJECTED` fields.
- Field-level qualifiers for collisions or renaming.
- Re-injection during an existing execution (e.g. on every Step).

## Non-goals

- Injection into function parameters directly, without a State field. Every value a function reads is a
  declared State field of its Flow, so where it comes from can be traced; parameter injection would hide that.
