# Flower Events - Engine Actions and Events

This document shows, in execution order, what the engine does and which Events it fires around it.
For Event Profiles, Event Functions and their concurrency see the README section
[Events and Event Concurrency](../README.md#events-and-event-concurrency).

Legend: hexagons `{{...}}` are Events, rectangles are engine actions, rounded boxes are the Flow's entry
and exit points. Every Event is dispatched as described in [Dispatching an Event](#dispatching-an-event),
and the engine proceeds to the next action only once the Event's blocking Event Functions are done.

## Flow lifecycle

```mermaid
flowchart TD
  start([runFlow]) --> create[Create Flow instance<br/>and EventProfile states]
  create -. "exception: future fails,<br/>no Events" .-> failedNoEvents([Flow future fails])
  create --> running

  subgraph running [Running Flow]
    BF{{BEFORE_FLOW}} --> setFirst[currentStep = firstStep]
    setFirst --> BS1{{BEFORE_STEP}}
    BS1 --> iter[[Step iteration<br/>see below]]
    iter --> terminal{Terminal<br/>Transition?}

    terminal -- no --> same{next Step ==<br/>currentStep?}
    same -- "yes: next iteration<br/>of the same Step" --> delay0[Wait for Transition delay, if any]
    delay0 --> iter
    same -- no --> AS1{{AFTER_STEP<br/>of the previous Step}}
    AS1 --> delay1[Wait for Transition delay, if any]
    delay1 --> setNext[currentStep = next Step]
    setNext --> BS2{{BEFORE_STEP<br/>of the next Step}}
    BS2 --> iter

    terminal -- yes --> AS2{{AFTER_STEP<br/>of the last Step}}
    AS2 --> delay2[Wait for Transition delay, if any]
    delay2 --> clear1[stepInfo = null]
    clear1 --> AF{{AFTER_FLOW}}
  end

  AF --> done([Flow future completes<br/>with Flow state])

  running -. "uncaught exception<br/>in any Function or FINALIZER" .-> clear2[stepInfo = null]
  clear2 --> FE{{FLOW_EXCEPTION}}
  FE --> failed([Flow future fails<br/>with the Flow exception])

  classDef event fill:#fff3cd,stroke:#b8860b,color:#000
  class BF,BS1,AS1,BS2,AS2,AF,FE event
```

Notes:

- Flow creation includes [Dependency Injection](dependency-injection.md) into the Flow and each EventProfile,
  followed by non-null verification of `INITIALIZED` / `INJECTED` fields, before `BEFORE_FLOW`.
  Constructors and EventProfile state factories run before their fields are injected. A creation failure
  fails the future without firing any Events, including `FLOW_EXCEPTION`; already injected fields aren't
  rolled back.
- `AFTER_STEP` of a Step fires only when the Flow moves to a different Step, or finishes. It fires as soon
  as the Transition is decided, *before* the Transition delay: the Step is done, and the delay belongs to
  the Transition. `BEFORE_STEP` of the next Step fires after the delay, when the Flow enters it.
  Transitions to the same Step only repeat the [Step iteration](#step-iteration), after the delay.
- `AFTER_STEP` and `AFTER_STEP_ITERATION` don't fire if the Flow fails: the Flow goes straight to
  `FLOW_EXCEPTION`.
- A failing `AFTER_FLOW` FINALIZER fails the Flow, which then runs `FLOW_EXCEPTION`. A failing
  `FLOW_EXCEPTION` FINALIZER is added to the Flow exception as suppressed.
- The Flow future completes only after the blocking Event Functions of `AFTER_FLOW` / `FLOW_EXCEPTION` are
  done; `NON_BLOCKING` ones may still be running.

## Step iteration

Each Step iteration is wrapped in `BEFORE_STEP_ITERATION` / `AFTER_STEP_ITERATION`. What happens inside
depends on the Step kind (`@StepInfo StepInfoPrm.isSimpleStep()`).

### Step Function + Transit Function

`@StepFunction` / `@StepCall` with a separate `@TransitFunction` / `@TransitCall`:

```mermaid
flowchart TD
  BSI{{BEFORE_STEP_ITERATION}} --> BE{{BEFORE_EXEC}}
  BE --> SF[Call Step Function,<br/>wait for its returned future]
  SF --> AE{{AFTER_EXEC}}
  AE --> BT{{BEFORE_TRANSIT}}
  BT --> TF[Call Transit Function<br/>with the Step's return value]
  TF --> AT{{AFTER_TRANSIT}}
  AT --> ASI{{AFTER_STEP_ITERATION}}
  ASI --> out([Transition])

  BE -. exception .-> catching
  SF -. exception .-> catching
  AE -. exception .-> catching
  catching{Transit Function catches<br/>exceptions?<br/>@InRetOrException}
  catching -- no --> fail([Flow fails])
  catching -- yes --> AE2{{AFTER_EXEC}}
  AE2 --> BT2{{BEFORE_TRANSIT}}
  BT2 --> TF2[Call Transit Function<br/>with the exception]
  TF2 --> AT

  BT -. exception .-> fail
  TF -. exception .-> fail
  AT -. exception .-> fail
  BT2 -. exception .-> fail
  TF2 -. exception .-> fail

  classDef event fill:#fff3cd,stroke:#b8860b,color:#000
  class BSI,BE,AE,BT,AT,ASI,AE2,BT2 event
```

Notes:

- The exception handling covers `BEFORE_EXEC`, the Step Function and `AFTER_EXEC` as a whole. So a FINALIZER
  failure in `BEFORE_EXEC` / `AFTER_EXEC` is also passed to a catching Transit Function. In that case
  `AFTER_EXEC` fires even though the Step Function didn't run (`BEFORE_EXEC` failed), or fires a second time
  (`AFTER_EXEC` failed).
- Exceptions in the Transit Function itself, or in `BEFORE_TRANSIT` / `AFTER_TRANSIT` FINALIZERs, fail the
  Flow.

### Simple Step

`@SimpleStepFunction`, or `@SimpleStepCall` of a Global Function: a single Function is both the Step and its
Transit.

```mermaid
flowchart TD
  BSI{{BEFORE_STEP_ITERATION}} --> BE{{BEFORE_EXEC}}
  BE --> F[Call the Function,<br/>wait for its returned Transition]
  F --> AE{{AFTER_EXEC}}
  AE --> BT{{BEFORE_TRANSIT}}
  BT --> AT{{AFTER_TRANSIT}}
  AT --> ASI{{AFTER_STEP_ITERATION}}
  ASI --> out([Transition])

  BE -. exception .-> fail([Flow fails])
  F -. exception .-> fail
  AE -. exception .-> fail
  BT -. exception .-> fail
  AT -. exception .-> fail

  classDef event fill:#fff3cd,stroke:#b8860b,color:#000
  class BSI,BE,AE,BT,AT,ASI event
```

Notes:

- `BEFORE_TRANSIT` and `AFTER_TRANSIT` both fire after the Function has returned, because there's no
  separate Transit call. Use `StepInfoPrm.isSimpleStep()` to avoid doing the same work in `AFTER_EXEC`
  and `AFTER_TRANSIT`.
- A Simple Step can't catch its own exceptions: any exception fails the Flow.

## Dispatching an Event

What the engine does for a single Event, across all EventProfiles of the Flow:

```mermaid
flowchart TD
  fire([Event fires]) --> NB[Start NON_BLOCKING functions<br/>of all EventProfiles,<br/>not awaited]
  fire --> profiles

  subgraph profiles [Per EventProfile, all EventProfiles in parallel]
    B[Run BLOCKING functions<br/>in parallel] --> S[Run SYNCHRONIZED functions<br/>sequentially]
  end

  profiles --> FIN[Run FINALIZER functions<br/>of all EventProfiles, sequentially,<br/>by finalizerPriority]
  FIN --> ok{Any FINALIZER<br/>failed?}
  ok -- no --> resume([Engine proceeds])
  ok -- yes --> fail([Remaining FINALIZERs skipped,<br/>exception propagates to the Flow])

  NB -. exception .-> report[Reported to EventExceptionHandler]
  B -. exception .-> report
  S -. exception .-> report
```

Parameters of `NON_BLOCKING` and `BLOCKING` Event Functions are read when the Event fires, so they don't
see EventProfile state updates made by `SYNCHRONIZED` / `FINALIZER` Event Functions of the same Event.

`NON_BLOCKING` Event Functions aren't awaited, so they may overlap with later Events, finish in no
particular order, and can even outlive the Flow. See
[Choosing a concurrency](../README.md#choosing-a-concurrency) in the README.

## Parameters

Event Functions are static, and get everything through parameters.

**EventProfile state.** An EventProfile's `@State` fields belong to one instance of the profile per Flow
instance, created with its registered state factory or no-arg constructor, or supplied in `FlowResume` or to `FlowResumer.start`.
`@In` / `@Out` / `@InOut` refer to these fields, not to the Flow's state:

- `@Out` / `@InOut` are only allowed in `SYNCHRONIZED` and `FINALIZER` Event Functions (rejected at
  `initialize()` otherwise), so state updates never race;
- parameters are read when the Event fires, so Event Functions of the same Event don't see each other's
  updates; the next Event does.

**Injected dependencies.** An EventProfile can declare `@State(init = Init.INJECTED)` fields and read them with
`@In`, including at `BEFORE_FLOW`. It gets its own `@Inject` plus engine-default DI profiles, not the Flow's
attachments. Injected fields are read-only even in `SYNCHRONIZED` / `FINALIZER` functions; use separate State
fields for per-Flow data. Shared dependency objects must be thread-safe across Flows. See
[Injecting into an EventProfile](dependency-injection.md#injecting-into-an-eventprofile).

**Initialization check.** `initialize()` verifies that an Event Function never reads a field that may still
be null. A field counts as initialized for an Event if:

- it's initialized on creation: not `@Nullable`, and `final`, of a primitive type, or declared
  `@State(init = Init.INITIALIZED)` or `@State(init = Init.INJECTED)`; or
- an Event that fires earlier writes it with a mandatory `@Out` / `@InOut`.

For this check, Events fire in this order:

```
BEFORE_FLOW → BEFORE_STEP → BEFORE_STEP_ITERATION → BEFORE_EXEC → AFTER_EXEC → BEFORE_TRANSIT
  → AFTER_TRANSIT → AFTER_STEP_ITERATION → AFTER_STEP → AFTER_FLOW
```

`FLOW_EXCEPTION` can fire at any point, so it counts only fields written up to `BEFORE_EXEC`.

The check applies to `@In` and `@InOut` parameters. To read a field that may not be initialized, use one of:

| Parameter | If the field is null |
|---|---|
| `@In @Nullable` | the parameter is null |
| `@InOut NullableInOutPrm<T>` | `getInValue()` returns null |
| `@In(throwIfNull = true)` / `@InOut(throwIfNull = true)` | the Event Function fails at runtime |

**Flow state.** `@InFromFlow` reads a field of the Flow's state. It's read-only: Event Functions can't
change Flow state. The parameter must be `@Nullable`.

**Whole states, `FINALIZER` only.** `@FlowState` is the Flow's state object itself, and
`@EventProfileStates` (`Map<Class<?>, Object>`, unmodifiable) the states of all the Flow's EventProfiles,
including the calling one, by EventProfile class. They're meant for reading everything at once, e.g. to
persist a Flow. They're allowed only in `FINALIZER` Event Functions (rejected at `initialize()` otherwise),
in any Event: that's where all other blocking Event Functions of the Event are done, and none run
concurrently, so the states are consistent. `NON_BLOCKING` Event Functions of this or earlier Events may still
be running, though: they can't update state through parameters, but can change mutable objects the states
refer to, and nothing makes a read atomic against that. So data read this way must not be changed by
`NON_BLOCKING` Event Functions. Read what you need in the function's body, and if it returns a future (e.g. an
async write), take your copy (e.g. serialize) before returning it, i.e. before the Flow moves on.
They're the live objects, not copies, and read-only by contract: Event Functions must not change them.
`@FlowState`'s type must be the Flow's type or one of its supertypes, e.g. `Object` in a profile shared by
several FlowTypes, and `@EventProfileStates`'s must be able to hold a `Map<Class<?>, Object>` (e.g.
`Map<?, ?>`); generic arguments are checked too. An `@EventCall` may declare the Global Function's
`@FlowState` type or a narrower one, not a wider one.

**Context.** `@FlowInfo` (`FlowInfoPrm`: FlowId, Flow name and type) and `@EventInfo` (the `EventType`)
are available in all Events; `@StepInfo`, `@TransitionInfo` and `@FlowException` only in some, see
[Event reference](#event-reference). `@Exec` provides Flower's executor.

Step-only parameters are not available in Event Functions: `@EventBus`, `@FlowFactory`, `@FlowRepo`,
`@StepRef`, `@Terminal`, `@InRet`, `@InRetOrException`.

```java
@EventProfileContainer(name = "StepTimer")
public class StepTimerProfile {
  @State @Nullable Long stepStartedAt;

  @EventFunction(types = EventType.BEFORE_STEP, concurrency = Concurrency.SYNCHRONIZED)
  static void start(@Out OutPrm<Long> stepStartedAt) {
    stepStartedAt.setOutValue(System.currentTimeMillis());
  }

  @EventFunction(types = EventType.AFTER_STEP)  // NON_BLOCKING
  static void report(@In Long stepStartedAt, @StepInfo StepInfoPrm step, @FlowInfo FlowInfoPrm flow,
                     @InFromFlow @Nullable String symbol) {
    log(flow.flowId(), symbol, step.stepName(), System.currentTimeMillis() - stepStartedAt);
  }
}
```

`report` can use a non-`@Nullable` `@In Long stepStartedAt`, because `BEFORE_STEP` always fires before
`AFTER_STEP` and `start` sets it with a mandatory `@Out`.

## Event reference

| Event | Fired | `@StepInfo` | `@TransitionInfo` | `@FlowException` |
|---|---|---|---|---|
| `BEFORE_FLOW` | once, before the first Step | | | |
| `BEFORE_STEP` | when the Flow enters a Step (incl. the first one) | yes | | |
| `BEFORE_STEP_ITERATION` | before each iteration of a Step | yes | | |
| `BEFORE_EXEC` | before the Step Function | yes | | |
| `AFTER_EXEC` | after the Step Function, or on its exception if the Transit Function catches it | yes | | |
| `BEFORE_TRANSIT` | before the Transit Function (Simple Step: after the Function) | yes | | |
| `AFTER_TRANSIT` | after the Transition is decided | yes | yes | |
| `AFTER_STEP_ITERATION` | after each iteration of a Step | yes | yes | |
| `AFTER_STEP` | when the Flow leaves a Step: right after its last iteration, before the Transition delay | yes | yes | |
| `AFTER_FLOW` | once, after the last Step | | | |
| `FLOW_EXCEPTION` | once, if the Flow fails (incl. a failing `AFTER_FLOW` FINALIZER) | | | yes |

`@FlowInfo` and `@EventInfo` are available in all Events; `@FlowState` and `@EventProfileStates` too, in
`FINALIZER`s only.
