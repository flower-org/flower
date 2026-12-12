# Flower — Mega-review

I reviewed the four features in the `flower` submodule at commit `065228c`, including their public APIs, implementation, documentation, existing tests, and interactions with the execution engine.

**My overall impression is positive.** These features fit together surprisingly well. Flower is evolving from a strongly validated asynchronous state-machine engine into a more general-purpose workflow execution framework, without sacrificing much of its original programming model.

However, I found several correctness issues, particularly around **execution ownership during resume, cancellation semantics, Event Bus lifecycle, and the interaction between resume and acyclic validation**.

I would address those before considering the new functionality production-hardened.

**Review limitation:** This is a static review. Neither a Java runtime nor Gradle was available in the execution environment, and the repository has no Gradle wrapper, so I couldn't independently execute the test suites or benchmarks. The performance findings below are based on implementation complexity, not measured timings.

No source files were modified.

---

# 1. Executive summary

| Feature | Design | Correctness | Usability | Performance | Overall |
|---|---|---|---|---|---|
| Event Bus | Excellent | Good, with lifecycle issues | Very good | Very good | **8/10** |
| Acyclic flow validation | Very good | Good within its stated scope | Excellent | Potential startup bottlenecks | **8/10** |
| Resume Flow | Excellent concept | Needs hardening | Very good | Good | **7/10** |
| Dependency Injection | Excellent | Very good | Good | Good | **8.5/10** |

These scores are qualitative engineering assessments, not benchmark results.

## Findings by priority

| ID | Severity | Feature | Finding |
|---|---|---|---|
| RES-01 | 🔴 High | Resume | Concurrent resumes can execute the same FlowId twice |
| RES-02 | 🔴 High | Resume | Cancelling a Flow future can release ownership while execution continues |
| RES-03 | 🟠 Medium | Resume | Completed flows can temporarily prevent legitimate immediate resume |
| RES-04 | 🟠 Medium | Resume | Custom FlowId implementations can break child-flow execution |
| RES-05 | 🟠 Medium | Resume | Polymorphic child-flow dispatch loses parent identity |
| BUS-01 | 🟠 Medium | Event Bus | Unregistered futures can retain the entire bus |
| BUS-02 | 🟠 Medium | Event Bus | Re-registering a fired future can produce duplicate queued deliveries |
| BUS-03 | 🟠 Medium | Event Bus | Normal timeout completion can leave stale poll waiters |
| DAG-01 | 🟠 Medium | Acyclic | Resume can enter graphs excluded from acyclic validation |
| DAG-02 | 🟠 Medium | Acyclic | Reachability caching can consume quadratic memory |
| DI-01 | 🟡 Low | DI | Late profile registration repeatedly resolves existing bindings |
| DI-02 | 🟡 Low | DI | Partial injection makes retrying with the same state difficult |
| BUS-04 | 🟡 Low | Event Bus | Registration uses equality rather than identity |
| BUS-05 | 🟡 Low | Event Bus | Update sequence overflow can break the polling adapter |
| RES-06 | 🟡 Low | Resume | Extremely large transition delays fail inconsistently |

Some findings are implementation bugs, some are existing engine limitations exposed by the new features, and others are intentional design tradeoffs worth reconsidering. I'll distinguish them below.

---

# 2. Event Bus

## Overall assessment

**This is one of my favorite additions to Flower.**

It addresses a very practical problem: a Flow wants to react to multiple independent asynchronous sources without blocking an executor thread, repeatedly polling, or constructing complicated `CompletableFuture.anyOf()` chains.

The combination of:

- `FlowEventBus`
- `PushToPollAdapter`
- `Pollable`
- `@EventBus`
- `next(Duration)`

forms a useful asynchronous programming model.

Conceptually, it gives Flower something similar to Rust's `FuturesUnordered`, with a relatively simple Java API.

## 2.1. What is particularly good

### Single-consumer semantics

Rejecting a second pending `next()` is the right decision.

Returning the same pending future to multiple consumers would create surprisingly difficult ownership and cancellation problems.

The current restriction makes mistakes fail visibly.

### Completion outside locks

`FlowEventBus.dispatch()` releases its lock before completing the consumer's future.

This is extremely important because `CompletableFuture` continuations can execute synchronously in the completing thread.

It allows patterns such as registering another future, calling `next()` again, or changing subscriptions from a completion callback.

### Cancellation and timeout handling

The `Pending.inFlight` mechanism is thoughtful.

In particular:

```java
if (!wasDelivered) {
    fired.addFirst(inFlight);
}
```

preserves the event when cancellation or timeout wins the completion race.

The distinction between pending, in-flight, delivered, and requeued futures is justified here. I would **not** simplify this implementation just because it looks more complicated than an ordinary queue.

### Ring-buffer polling

`PushToPollAdapter` has a good basic algorithm:

- Constant-time insertion into the buffer.
- Constant-time calculation of the first relevant update.
- Work proportional to the number of returned updates.
- Bounded update history.
- Explicit detection of missed updates through sequence numbers.

This is particularly appropriate for market-data-like workloads.

---

## BUS-01 — Unregistered futures retain the bus

**Severity: 🟠 Medium, potentially high for long-lived applications**

**Location:** `eventbus/FlowEventBus.java:85–116`

Registration installs this callback:

```java
future.whenComplete((result, error) -> onFired(future));
```

The callback captures the bus instance.

However, `unregister()` only removes the future from the internal collections.

It does not detach the callback.

Consider:

```java
CompletableFuture<?> externalFuture = getLongLivedFuture();

FlowEventBus bus = new FlowEventBus();

bus.register(externalFuture);
bus.unregister(externalFuture);

bus = null;
```

If `externalFuture` remains reachable and never completes, its completion callback can retain the bus.

The retention chain is:

```text
External future
    ↓
Completion callback
    ↓
FlowEventBus
    ↓
Other registered futures
    ↓
Buffered fired futures
    ↓
Their associated objects
```

This contradicts the practical implication of the current documentation:

> The bus owns no resources: to stop, cancel the pending result (if any) and drop the bus.

Dropping the bus reference is not necessarily sufficient.

There is a second consequence:

```java
for (...) {
    bus.register(longLivedFuture);
    bus.unregister(longLivedFuture);
}
```

Each iteration installs another callback on the same incomplete future.

Even though the bus's internal collections remain small, the external future accumulates completion callbacks.

### Recommendation

Introduce an explicit registration object whose reference back to the bus can be cleared upon unregistration.

Conceptually:

```java
final class Registration {
    @Nullable FlowEventBus owner;

    void fired() {
        FlowEventBus bus = owner;
        if (bus != null) {
            bus.onFired(this);
        }
    }

    void detach() {
        owner = null;
    }
}
```

The actual implementation needs appropriate concurrency guarantees and registration-generation checks.

An explicit `close()` operation could also make lifecycle management clearer.

I would not automatically cancel externally supplied futures. The bus does not necessarily own them.

---

## BUS-02 — Duplicate queued deliveries

**Severity: 🟠 Medium**

**Location:** `eventbus/FlowEventBus.java:54–56,85–96,250–261`

The registered set and fired queue represent separate states.

When a future fires, it is removed from `registered` immediately:

```java
if (!registered.remove(future)) {
    return;
}
fired.addLast(future);
```

Consequently:

```java
FlowEventBus bus = new FlowEventBus();

CompletableFuture<Integer> future =
    CompletableFuture.completedFuture(42);

bus.register(future);
bus.register(future);
bus.register(future);
```

All three registrations can enqueue the same future.

A consumer can subsequently receive it three times.

This is inconsistent with the internal comment:

```java
/** ... never holds duplicates, as firing unregisters. */
```

It also creates surprising behavior for `unregister()`:

```java
bus.unregister(future);
```

`Deque.remove()` removes only one occurrence.

The other occurrences remain queued.

### Is this technically an API violation?

There is some ambiguity. The public contract says a fired future is no longer registered, and existing tests intentionally support registering a completed future again.

However, I would distinguish between:

1. Re-registering a completed future **after delivery**.
2. Re-registering a completed future **while it is still awaiting delivery**.

The first is useful and intentional.

The second is likely an accidental duplicate in most applications.

### Recommendation

Track registrations through their complete lifecycle:

```text
REGISTERED → FIRED → IN_FLIGHT → DELIVERED
      ↓         ↓
  UNREGISTERED
```

Prevent duplicate registration until the previous delivery has been consumed, or explicitly document duplicate delivery semantics and make `unregister()` consistent with them.

---

## BUS-03 — Poll waiters can accumulate after normal timeout completion

**Severity: 🟠 Medium**

**Location:** `eventbus/PushToPollAdapter.java:115–125`

The adapter removes a waiter when its future completes exceptionally:

```java
future.whenComplete((updates, error) -> {
    if (error != null) {
        removeWaiter(waiter);
    }
});
```

Cancellation and `orTimeout()` are covered.

But this common pattern is not:

```java
adapter.poll(lastUpdate)
    .completeOnTimeout(
        List.of(),
        5,
        TimeUnit.SECONDS);
```

`completeOnTimeout()` completes normally.

Therefore, if the source remains quiet, the completed waiter stays in `waiters` until the adapter receives another value or is closed.

An application repeatedly using this pattern against an idle source can accumulate indefinitely many completed waiters.

### Recommendation

Remove the waiter on every completion:

```java
future.whenComplete(
    (updates, error) -> removeWaiter(waiter));
```

The normal delivery path already removes the waiter before completing it, so this would ordinarily be a redundant set removal. It is worth investigating an optimization if the additional lock acquisition proves material.

Also document that `FlowEventBus.next(timeout)` times out the **wait**, not the underlying registered poll. Consumers should reuse outstanding polls rather than continually creating replacements.

---

## BUS-04 — Equality versus identity

**Severity: 🟡 Low**

**Location:** `eventbus/FlowEventBus.java:54,112,254`

The public contract identifies fired futures by their instance.

However:

```java
private final Set<CompletableFuture<?>> registered =
    new HashSet<>();
```

uses `equals()` and `hashCode()`.

Most `CompletableFuture` implementations use identity equality, so ordinary usage is fine.

A subclass overriding equality could cause two independent futures to be treated as one.

If identity is the intended contract, I would use:

```java
Collections.newSetFromMap(new IdentityHashMap<>())
```

and apply identity semantics consistently when removing queued futures as well.

---

## BUS-05 — Sequence overflow

**Severity: 🟡 Low**

**Location:** `eventbus/PushToPollAdapter.java:80,157`

`startAfter` accepts every non-negative `long`.

This permits:

```java
new PushToPollAdapter<String>(
    10,
    Long.MAX_VALUE - 1);
```

The next update reaches `Long.MAX_VALUE`.

The iteration:

```java
for (long no = from; no <= lastUpdateNo; no++)
```

can then overflow past `Long.MAX_VALUE` and continue incorrectly.

Further updates also overflow the sequence and eventually break ring-buffer indexing.

This is unlikely to happen through ordinary operation, but it is reachable immediately through the public constructor.

A checked increment and overflow-safe iteration would make the behavior deterministic.

---

## 2.2. Event Bus performance

| Operation | Current complexity | Assessment |
|---|---:|---|
| Register | O(1) average | Good |
| Fire | O(1) average | Good |
| `next()` with queued data | O(1) | Good |
| `next(Duration.ZERO)` | O(1) | Excellent |
| Unregister | O(Q) worst case | Potential concern |
| Adapter accept | O(W + returned updates) | Reasonable |
| Adapter poll | O(K) | Good |

Where:

- `Q` = queued fired futures.
- `W` = waiting consumers.
- `K` = returned updates.

One detail worth noting is that `unregister()` searches `fired` even when the future was successfully removed from `registered`.

For workloads with large queues and frequent subscription changes, this could become expensive.

I would not optimize it before measuring.

### Event Bus verdict

**Keep the architecture. Harden lifecycle semantics.**

The concurrency design is substantially better than a naive `anyOf()` implementation. The biggest practical risk is object retention, rather than locking or ordinary dispatch performance.

---

# 3. Checking acyclic Flow graphs

## Overall assessment

This is a very strong feature for Flower.

Many workflow engines either:

- assume workflows are DAGs;
- provide unrestricted state machines;
- or discover cycles only during execution.

Flower now supports both unrestricted state machines and explicitly validated DAG-like workflows.

```java
@FlowType(
    firstStep = "start",
    acyclic = true)
```

is a particularly good API because it adds a meaningful guarantee without complicating ordinary Flow declarations.

## 3.1. What is particularly good

The validator does considerably more than detecting local step cycles.

It accounts for:

- Reachable step transitions.
- Child-flow factories.
- Transitive child-flow calls.
- Recursive Flow call chains.
- Registered Flow subtypes.
- Generic specializations.
- Dynamic factories that cannot be statically proven safe.
- Inheritance of the acyclic requirement.

The `VISITING` versus `VERIFIED_ACYCLIC` distinction in the step traversal is correct for ordinary directed-graph cycle detection.

The diagnostic messages also carry useful call-chain information.

For a framework emphasizing startup validation, that is important.

---

## DAG-01 — Resume can bypass the acyclic guarantee

**Severity: 🟠 Medium**

**Locations:**

- `engine/runner/AcyclicFlowValidator.java:190–265`
- `engine/runner/ResumeValidator.java:46–91`
- `engine/runner/FlowExecImpl.java:233–255`

This is the most interesting interaction between two of the new features.

The acyclic validator starts traversal from:

```java
currentFlow.firstStepName
```

It checks reachable steps.

Resume, meanwhile, permits any known step:

```java
stepCall = flowCallContext.stepCalls.get(step);
```

Consider the following graph:

```text
               Normal execution
                      ↓
START ──────────────► END


               Disconnected graph

A ─────────► B
▲            │
└────────────┘
```

If disconnected steps are present in the configured Flow, the acyclic validator does not visit `A` and `B`.

But the resumer can explicitly start there:

```java
FlowResume.after(EventType.BEFORE_EXEC, state)
    .step("A")
    .build();
```

Execution can now enter a cycle despite the Flow being marked `acyclic = true`.

The same concern applies to unreachable dynamic factories or child-flow calls.

### There is another dimension

Manual resume intentionally permits a caller to force an alternative transition.

For example:

```text
A → B → C → END
```

A caller may resume after `C` and provide `A` as the next step.

This is documented as a manual intervention capability, and I would not classify it as an implementation bug by itself.

However, the guarantee must be described precisely.

### Recommendation

Choose and document one of these contracts:

| Contract | Meaning |
|---|---|
| Normal-entry acyclicity | All paths reachable from the designated first step are acyclic |
| All-entry acyclicity | Every step is a valid resume entry and every declared continuation is acyclic |
| Strict execution acyclicity | Resume must additionally obey declared transitions and execution-history constraints |

**I recommend all-entry acyclicity for the structural validator**, while preserving manual transition overrides as an explicitly documented exception.

With Resume now a first-class Feature, every step is potentially an entry point.

A useful alternative would be to validate disconnected components separately and expose their status to the resume validator, without changing normal initialization rules.

---

## DAG-02 — Reachability caching can consume quadratic memory

**Severity: 🟠 Medium for large engines**

**Location:** `engine/runner/AcyclicFlowValidator.java:83–190`

The validator stores:

```java
Map<String, Set<Class<?>>>
    verifiedReachableClassesByKey;
```

Each specialization caches the entire set of transitively reachable Flow classes.

Consider a simple chain:

```text
F1 → F2 → F3 → ... → Fn
```

The cached sets contain approximately:

```text
F1: n classes
F2: n - 1 classes
F3: n - 2 classes
...
Fn: 1 class
```

Total:

```text
n × (n + 1) / 2
```

| Number of Flows | Cached class references |
|---:|---:|
| 100 | 5,050 |
| 1,000 | 500,500 |
| 5,000 | 12,502,500 |
| 10,000 | 50,005,000 |

These are entries in hash sets, not merely compact references in an array.

For large graphs, initialization memory can become substantial.

Generic specialization can increase the number of cache keys further.

### Why the current cache exists

The implementation needs to know whether a previously validated specialization reaches a Flow currently on the traversal stack.

That is a legitimate concern.

I would not replace it with a simple:

```java
Set<String> verified;
```

without carefully preserving detection of recursive calls across specialization boundaries.

### Recommendation

Possible optimizations:

1. Assign compact integer IDs to Flow classes and use `BitSet` for reachability.
2. Cache shared immutable reachability representations.
3. Separate raw Flow topology from specialization-dependent edge filtering.
4. Measure initialization memory before redesigning the algorithm.

A `BitSet` would be a relatively conservative optimization preserving much of the current logic.

---

## 3.2. Subtype discovery cost

For every reachable Flow factory, the validator iterates over all registered Flows:

```java
for (FlowCallContext candidate : allFlows) {
    ...
    GenericSubtypeMatcher.matchCandidateType(...);
}
```

The initial raw-class assignability check is cheap, which is good.

Nevertheless, the candidate-discovery work is approximately:

```text
O(reachable factory references × registered Flow classes)
```

before accounting for generic matching and specialization expansion.

For engines containing hundreds of independent flows, many scans will reject practically every candidate.

### Recommendation

Build or lazily cache:

```java
Map<Class<?>, List<FlowCallContext>> registeredSubtypes;
```

Then apply generic matching to the much smaller list of raw-type-compatible candidates.

This can be implemented independently of the generic matching algorithm.

---

## 3.3. Recursive traversal depth

Both step traversal and child-flow traversal use Java recursion.

For ordinary applications, this is perfectly reasonable.

However, sufficiently deep generated Flows or call chains may produce a `StackOverflowError` during `initialize()`.

The existing nullability graph traversal also needs consideration if the objective is to support very deep workflows.

I would treat this as a scalability limitation, not an urgent defect.

---

## 3.4. GenericSubtypeMatcher complexity

`GenericSubtypeMatcher.java` is a particularly large and sophisticated component.

The sophistication is understandable: proving which registered generic subtypes can actually be invoked is considerably harder than checking raw Java assignability.

My concern is the **long-term ownership cost**.

Flower now has several places that reason about generic relationships:

- `TypeComparator`
- `ParameterizedTypeComparator`
- Generic comparison contexts
- `GenericSubtypeMatcher`
- DI materialized-type matching

They have different responsibilities, so merging them indiscriminately would be a mistake.

However, inconsistent assumptions between these components could eventually result in:

- A Flow factory accepted by ordinary parameter validation but ignored by the acyclic validator.
- A valid specialization rejected by acyclic validation.
- Different treatment of generic bounds, arrays, or wildcards.

I would establish shared compatibility tests specifically for the boundary between ordinary Flow factory validation and acyclic subtype matching.

### Acyclic validation verdict

**Excellent feature with a potentially expensive implementation.**

The most important design decision is defining what acyclicity means now that arbitrary resume entry points exist.

The second priority is avoiding unnecessary candidate scans and large transitive reachability sets.

---

# 4. Resume Flow

## Overall assessment

**This is the most consequential feature of the four.**

Resume changes the engine's execution model more significantly than it may initially appear.

Previously, an execution broadly followed:

```text
Create → Start → Execute → Finish
```

Now execution can originate at almost every meaningful lifecycle boundary, with externally supplied state, identity, and transition information.

That makes Resume useful for:

- Persistence and recovery.
- Debugging.
- Manual intervention.
- Workflow migration.
- Testing intermediate states.
- Continuing work performed outside the engine.

Keeping Resume independent of persistence is absolutely the right architectural decision.

## 4.1. What is particularly good

### Event-relative resume

```java
FlowResume.after(EventType.AFTER_STEP, state)
    .step("prepare")
    .nextStep("execute")
    .build();
```

The exclusive meaning of `after` gives the API a precise interpretation.

This is considerably better than introducing loosely defined concepts such as:

```java
resumeAtStep(...)
resumeAtTransition(...)
resumeAfterFunction(...)
```

that can easily develop inconsistent event behavior.

### Shared execution machinery

`FlowExecImpl.execute()` is shared between fresh and resumed execution.

The engine does not have a completely separate resume interpreter.

That reduces the likelihood of two execution models gradually diverging.

### Validation

I particularly like the checks for:

- Unknown steps.
- Missing transitions.
- Unexpected transitions.
- Step exceptions without an appropriate transit handler.
- Simple-step versus ordinary-step differences.
- `AFTER_STEP` with a self-transition.
- Invalid EventProfile states.
- Negative remaining delays.

These are meaningful fail-fast checks.

### Terminal resumes

Resuming after `AFTER_FLOW` or `FLOW_EXCEPTION` without constructing execution state or injecting dependencies is correct.

A completed Flow should not need to reacquire runtime dependencies simply to represent its completed outcome.

---

## RES-01 — Concurrent resumes can execute the same FlowId twice

**Severity: 🔴 High**

**This is the first issue I would fix.**

**Locations:**

- `engine/runner/FlowExecImpl.java:137–191`
- `engine/runner/FlowExecImpl.java:198–210`
- `engine/runner/FlowRunner.java:212–232`

The current code checks:

```java
if (flowRunner.getActiveFlow(flowId) != null) {
    throw new IllegalArgumentException(
        "Flow [" + flowId + "] is already running");
}
```

However, it registers the Flow later:

```java
flowExecCallback.flowStarted(flowId, result);
```

which eventually executes:

```java
activeFlows.put(flowId, flow);
```

The check and registration are not atomic.

Worse, state creation, dependency injection, and execution startup occur between them.

### Possible interleaving

| Thread A | Thread B |
|---|---|
| Checks FlowId — absent | |
| | Checks FlowId — absent |
| Creates Flow | |
| | Creates Flow |
| Starts execution | |
| | Starts execution |
| Registers future A | |
| | Registers future B |

Both Flow executions are now active.

Only the second future remains visible in `activeFlows`.

This can lead to:

- Duplicate business operations.
- Duplicate child flows.
- Duplicate external API calls.
- Incorrect `@FlowRepo` lookups.
- Incorrect completion caching.
- Removal of the wrong active execution.

The existing running-ID rejection test covers an already registered Flow, but that is different from two simultaneous attempts to acquire the same identity.

### The cleanup makes it worse

```java
CompletableFuture<Object> flow =
    Preconditions.checkNotNull(activeFlows.get(flowId));

flowsCache.put(flowId, flow);
activeFlows.remove(flowId);
```

The completion handler does not know which particular execution it is finishing.

If A completes while B is registered, A can cache and remove B's future.

### Recommendation

Reserve the execution identity **before any execution side effects**.

Conceptually:

```java
CompletableFuture<T> execution = new CompletableFuture<>();

if (activeFlows.putIfAbsent(flowId, execution) != null) {
    throw new IllegalArgumentException(...);
}
```

Then:

1. Validate input that can be validated without acquiring ownership.
2. Atomically reserve the identity.
3. Create state and inject dependencies.
4. Start execution.
5. Complete the reserved execution.
6. Release ownership using the exact execution instance.

Cleanup must be conditional:

```java
activeFlows.remove(flowId, expectedExecution);
```

The completion-cache publication also needs to be coordinated with ownership release.

A reservation token or dedicated execution record would make this cleaner than using arbitrary futures as ownership tokens.

---

## RES-02 — Cancelling the returned Flow future does not necessarily stop execution

**Severity: 🔴 High**

**Locations:**

- `conf/FlowFuture.java`
- `engine/runner/SimpleFlowFuture.java:18–22`
- `engine/runner/FlowExecImpl.java:150–191`
- `engine/runner/FlowExecImpl.java:638–744`
- `utilities/FuturesTool.java:24`

This issue appears to be an existing execution-engine limitation whose consequences become more serious with Resume.

The engine exposes its completion future directly:

```java
flowFuture.getFuture().cancel(false);
```

Registration cleanup is tied to the completion of that future.

However, the internal execution chain uses an independent:

```java
CompletableFuture<T> settableFlowFuture
```

and `FuturesTool` explicitly documents:

> Cancelling a returned future does not cancel its inputs.

The execution continuation does not generally check whether the externally returned future has been cancelled.

### Example

```java
FlowFuture<MyFlow> first = resumer.resume(request);

first.getFuture().cancel(false);
```

The externally visible execution is now cancelled.

The active-flow cleanup can remove its registration.

Meanwhile, the original execution may still be waiting for a timer or external future.

A second resume using the same identity can then be accepted.

When the original timer or external future completes, the previous execution may continue.

```text
Execution A:  Running ─── Wait ───────────── Continue
                            │
                      Future cancelled
                            │
Execution B:                └── Resume ───── Continue
```

There are now two executions operating under the same conceptual identity.

### Recommendation

Separate three concepts:

| Concept | Responsibility |
|---|---|
| Execution completion | The engine has genuinely stopped executing the Flow |
| Client observation | A caller is interested in the result |
| Cancellation request | A caller requests that execution stop |

At minimum, the mutable client-visible future should not independently release execution ownership while the engine continues executing.

Longer term, Flower could introduce explicit cooperative cancellation semantics.

For example:

```java
flowFuture.requestCancellation();
```

The engine could then stop scheduling subsequent steps and perform appropriate lifecycle cleanup.

It should not imply that already-running external operations can always be interrupted or rolled back.

---

## RES-03 — Immediate resume after completion can be rejected

**Severity: 🟠 Medium**

**Location:** `engine/runner/FlowExecImpl.java:184–191`

The active-flow cleanup is scheduled asynchronously:

```java
FuturesTool.whenAllCompleteRun(
    List.of(result),
    () -> flowExecCallback.flowFinished(flowId),
    scheduler);
```

This means completion and deregistration are not the same event.

Consider:

```java
first.getFuture().join();

FlowFuture<MyFlow> second =
    resumer.resume(requestWithSameId);
```

The first future has completed.

But the scheduler may not yet have executed `flowFinished()`.

The second call can still receive:

```text
Flow [...] is already running
```

This is particularly surprising for terminal resumes, whose result may already be completed at registration time.

### Recommendation

Define a consistent observable lifecycle:

> Once the execution completion is published to the caller, the execution identity is available for reuse, subject to the engine's ownership policy.

This should be addressed together with RES-01 and RES-02, rather than by checking `isDone()` in isolation.

---

## RES-04 — The public FlowId abstraction is not fully supported

**Severity: 🟠 Medium**

**Locations:**

- `conf/FlowId.java`
- `conf/FlowResume.java:168–172`
- `engine/runner/FlowExecImpl.java:80–83,98–101`

The public resume API accepts:

```java
FlowId
```

which is an interface.

A caller can reasonably supply:

```java
class BusinessFlowId implements FlowId {
    ...
}
```

But child-flow creation performs:

```java
new FlowerId((FlowerId) parentFlowId);
```

Consequently, a resumed Flow with a custom identity may work perfectly until it starts a child Flow.

At that point, it can fail with `ClassCastException`.

### Recommendation

Either:

- Support the `FlowId` abstraction throughout child identity creation.
- Or explicitly restrict externally supplied IDs to `FlowerId` and reject unsupported implementations immediately.

I prefer the first option, potentially through a FlowId factory.

There is already a relevant TODO in the implementation.

---

## RES-05 — Polymorphic child-flow dispatch loses parent identity

**Severity: 🟠 Medium**

**Location:** `engine/runner/FlowExecImpl.java:98–115`

Consider a factory declared for a base Flow type:

```java
@FlowFactory FlowFactoryPrm<BaseFlow> factory
```

and execution:

```java
factory.runChildFlow(new DerivedFlow());
```

The initial child invocation creates a new identity containing the parent:

```java
final FlowerId flowId =
    new FlowerId((FlowerId) parentFlowId);
```

But when dispatching to the actual subtype:

```java
if (!flowState.getClass().equals(flowType)) {
    FlowExec childExec =
        flowRunner.getFlowExec(flowState.getClass());

    return childExec.runFlow(flowState);
}
```

The generated child identity is discarded.

The subtype executor starts a fresh root execution.

### Consequences

- Child Flow can lose its parent ID.
- Execution ancestry becomes inconsistent.
- Parent-child tracing is unreliable.
- Persistence or orchestration relying on FlowId ancestry can be affected.

This appears to be an existing engine defect rather than a regression introduced specifically by Resume.

However, the expanded support for polymorphic Flow execution and identity preservation makes it more important now.

### Recommendation

Dispatch to the actual executor while retaining the generated FlowId.

Prefer a shared internal execution API that takes an already allocated identity.

---

## RES-06 — Transition-delay overflow

**Severity: 🟡 Low**

**Location:** `engine/runner/FlowExecImpl.java:724–731`

Resume accepts non-negative `Duration` values.

Eventually:

```java
delay.toNanos()
```

can throw `ArithmeticException`.

The Event Bus already has a more robust implementation:

```java
private static long saturatedNanos(Duration timeout)
```

Flower should standardize duration conversion.

Either reject excessively large values consistently at API boundaries or saturate them consistently.

---

## 4.2. The `@Resumed` flag (now `@RuntimeStateSetup`)

The addition of:

```java
@Resumed ResumedPrm resumed
```

and particularly:

```java
resumed.restore(...)
```

is a good solution to runtime-state reconstruction.

The non-blocking, shared restoration approach is preferable to making execution threads wait on a synchronized initializer.

However, there is an important usability constraint.

### A single shared flag means a single restoration domain

Suppose a Flow has two independent runtime dependencies:

```java
RuntimeConnection connection;
RuntimeSubscription subscription;
```

And different Steps contain:

```java
resumed.restore(connection::connect);
```

and:

```java
resumed.restore(subscription::subscribe);
```

The first successful restore clears the shared flag.

The second restoration may never happen.

This is consistent with the design, and the README already recommends using a shared runtime holder.

I would reinforce the rule:

> Every call to `restore()` for the same Flow must be capable of restoring the complete runtime state represented by that flag.

I would not add multiple named restoration flags yet. The current model is simpler and sufficient for many applications.

### Update: replaced by `@RuntimeStateSetup`

This finding was resolved by redesigning the flag rather than only documenting the rule:

- **A fresh start needs the same setup as a resume.** The flag was only set by `FlowResumer.resume`, so a Flow
  started with `runFlow` needed a second path to establish runtime state. The README's own example didn't have
  one: on a fresh start, `restore` returned without running, and the runtime holder's client stayed null. Now
  every execution, fresh or resumed (except terminal resumes after `AFTER_FLOW` / `FLOW_EXCEPTION`, which don't
  execute), starts with nothing set up, and the same code establishes runtime state in both cases.
- **Renamed** to match: `@Resumed ResumedPrm` is now `@RuntimeStateSetup RuntimeStateSetupPrm`, with
  `ensure(setup)` (was `restore`) and `isDone()` (was the inverse of `isResumed()`). `reset()` was removed
  rather than renamed: synchronous setup goes through `ensure` too, and check-then-mark wasn't atomic; marking
  a key done while its setup was still running could also expose half-set-up state, and block retries if the
  setup then failed. Whether the execution is a resume stays available as a read-only `wasResumed()`, for logical
  recovery (see 6.2).
- **Keyed setup domains,** contrary to the recommendation above: `ensure(key, setup)` and `isDone(key)` track
  each key separately, so the connection / subscription example becomes:

  ```java
  setup.ensure(CONNECTION, connection::connect);
  setup.ensure(SUBSCRIPTION, subscription::subscribe);
  ```

  Each key is set up once per execution, deduplicated and retried on its own; dependent keys compose with
  `thenCompose`. The keyless methods use a default key, which is just one more key, so a Flow with one runtime
  holder stays as simple as before. The cost is small (a lazily allocated map per execution), and it removes the
  pitfall instead of documenting it.
- **The rule above now applies per key:** every `ensure` call with the same key must set up the complete runtime
  state that key stands for. It's stated in the `RuntimeStateSetupPrm` Javadoc and the README. Keys also allow
  dependency cycles (A's setup ensures B, B's ensures A), which would wait forever; they aren't detected, and
  setup dependencies are documented as required to be acyclic.

---

## 4.3. Resume API ergonomics

The builder is flexible:

```java
FlowResume.after(EventType.AFTER_TRANSIT, state)
    .step("calculate")
    .nextStep("publish")
    .build();
```

But the valid combinations depend heavily on the chosen event.

The Javadoc table is excellent, although application developers still need to consult it.

In the future, convenience constructors could improve discoverability:

```java
FlowResume.beforeStepExecution(state, "calculate");

FlowResume.afterStep(
    state,
    "calculate",
    "publish");
```

I would keep the current event-based builder as the canonical representation.

I would not introduce a separate class hierarchy for every event unless actual users demonstrate difficulty with the API.

### Resume verdict

**Architecturally excellent, but execution ownership needs work.**

The builder and event-boundary model are good enough to retain.

The high-priority improvements belong in execution lifecycle management, not the resume representation.

---

# 5. Dependency Injection

## Overall assessment

**This is arguably the cleanest architectural addition of the four.**

The decision to inject dependencies into Flow state rather than introducing another category of function parameter is particularly good.

```java
@State(init = Init.INJECTED)
ApiClient client;
```

followed by:

```java
@SimpleStepFunction
static Transition execute(
    @In ApiClient client,
    @Terminal Transition end) {
    ...
}
```

preserves Flower's existing mental model:

```text
State
  ↓
Function parameters
  ↓
Function execution
  ↓
State updates
```

DI changes how state is initialized, not how functions receive data.

That is a strong design decision.

## 5.1. What is particularly good

### Registration-time validation

The moment the Flow is registered, its injected dependencies are resolved.

This provides meaningful fail-fast behavior for:

- Missing providers.
- Ambiguous providers.
- Incompatible types.
- Unresolved generic dependencies.
- Invalid injected fields.

It avoids discovering wiring mistakes during the first production execution.

### Transactional configuration changes

`FlowConfigurationRepo.registerDependencyInjectionProfile()` computes proposed bindings before publishing configuration changes.

If a newly registered default profile creates a collision, the previous configuration remains intact.

That distinction is important:

- Configuration registration is transactional.
- Runtime injection is not transactional.

The former is particularly well implemented.

### Explicit dependency identity

Using state names to match providers is appropriate for Flower.

It avoids type-only ambiguity:

```java
ApiClient tradingClient;
ApiClient reportingClient;
```

Both can have the same Java type while representing different services.

### No profile-order magic

Rejecting ambiguous providers instead of adopting an implicit last-registration-wins convention is correct.

Configuration order should not silently change which service a Flow uses.

### Preset policies

The three policies are practical:

| Policy | Use case |
|---|---|
| `FAIL` | Detect accidental pre-initialization |
| `PREFER_PRESET` | Tests, manually constructed state, explicit overrides |
| `PREFER_INJECTED` | Rebinding runtime dependencies |

`FAIL` is the right default.

### Injection of EventProfiles

Allowing EventProfiles to declare their own dependencies, independently from the Flow, keeps the components reusable.

A persistence, metrics, or notification EventProfile should not depend on the dependency declarations of every Flow to which it is attached.

---

## DI-01 — Registration cost can grow unnecessarily

**Severity: 🟡 Low**

**Location:** `engine/configuration/FlowConfigurationRepo.java:66–97`

Every DI profile registration re-resolves previously registered Flow and EventProfile injection bindings.

This is required in some cases, particularly when introducing a new default profile.

However, it is potentially unnecessary for an ordinary non-default profile that cannot affect existing bindings.

A simplified cost model is:

```text
P = number of registered profiles
F = number of registered Flows
E = number of registered EventProfiles
```

Repeated late registration can perform approximately:

```text
O(P × (F + E))
```

binding-resolution passes, before accounting for reflection, field traversal, and provider matching.

If the number of applicable profiles also grows, the actual amount of work can grow faster.

### Recommendation

For practical purposes, document and encourage:

```java
registerDependencyInjectionProfile(...);
registerDependencyInjectionProfile(...);

registerEventProfile(...);
registerFlow(...);

initialize();
```

This is already close to the natural registration order.

If profiling demonstrates a real issue:

- Skip irrelevant re-resolution for non-default profiles where safe.
- Cache immutable injected-field metadata.
- Index consumers by dependency names.
- Re-resolve only potentially affected consumers.

Preserve the current transactional configuration behavior.

---

## DI-02 — Partial runtime injection complicates retries

**Severity: 🟡 Low — documented tradeoff**

**Locations:**

- `engine/runner/state/Injector.java`
- `engine/runner/FlowCallContext.java:106–134`
- `docs/dependency-injection.md:367–378`

Consider:

```java
@State(init = Init.INJECTED)
Client client;

@State(init = Init.INJECTED)
Repository repository;
```

If the client getter succeeds and the repository getter throws, the state can be left as:

```java
client != null
repository == null
```

Retrying the same instance under the default `FAIL` policy can fail because `client` is already initialized.

This can also happen across Flow state and EventProfile state.

Importantly, the documentation already describes this behavior clearly.

I therefore consider this an intentional limitation, not an undocumented correctness bug.

### Possible improvement

Separate injection into two phases:

```text
Phase 1:
    Check preset fields
    Resolve all required values
    Validate non-null results

Phase 2:
    Assign resolved values
```

This could significantly reduce partially initialized state.

It would not make external getter side effects transactional, and reflection assignment can still theoretically fail, so the guarantee should remain carefully scoped.

### Is it worth implementing?

Not urgently.

If DI getters are lightweight accessors to externally managed resources, most callers can simply construct fresh state for a retry.

---

## 5.2. Generic covariance and mutable dependencies

**Design consideration, not a recommendation to change Flower's type system.**

Flower's generic assignability semantics are intentionally covariant.

This is also used when resolving DI providers.

For example, conceptually:

```java
List<Integer>
```

can be supplied where the consumer expects:

```java
List<Number>
```

The danger is particularly visible for shared injected dependencies:

```java
numbers.add(3.14);
```

The original provider may subsequently retrieve that element as an `Integer`.

Preventing a Flow from assigning a new value to an injected field does not prevent mutation of the referenced object.

This matters more for DI than ordinary local state because the object may be shared between many concurrent Flows.

### Recommendation

Keep Flower's established covariance semantics, but emphasize immutable or read-oriented service interfaces for shared generic dependencies.

For example:

```java
interface PriceHistory {
    List<Price> recentPrices();
}
```

is generally a better injected dependency than a directly shared mutable collection.

---

## 5.3. DI profile implementation complexity

`DependencyInjectionProfileRecord` has fairly sophisticated handling of:

- Getter families.
- Inheritance.
- Interfaces.
- Overrides.
- Package-private access.
- Covariant return types.
- Nullable declarations.
- Generic type resolution.

This complexity is defensible if Flower intends to support ordinary Java service interfaces and implementations naturally.

However, I would resist expanding this feature into a general-purpose DI container.

Flower does not currently need to reproduce Spring or Guice.

I would keep the boundary:

```text
External application:
    Creates dependencies
    Configures dependencies
    Owns lifecycle
    Handles disposal
    Handles scopes

Flower:
    Validates dependency wiring
    Obtains dependency references
    Injects state
    Makes dependencies available to functions
```

That is a useful division of responsibility.

### Dependency Injection verdict

**Very good design. No major correctness defect identified in the reviewed binding and injection paths.**

The main priorities are preserving simplicity, limiting registration overhead, and making runtime lifecycle expectations obvious.

---

# 6. Cross-feature interactions

The individual features are good, but the most important risks emerge from combining them.

## 6.1. Resume + Dependency Injection

This combination is particularly well designed.

Consider:

```java
@FlowType(firstStep = "start")
@Inject(Services.class)
class PaymentFlow {

    @State(init = Init.INJECTED)
    PaymentClient client;

    @State
    String paymentId;

    @State
    int attempts;
}
```

Persistence can save the logical execution state without trying to serialize the client.

Resume can reconstruct the Flow and inject the current engine's client.

This is exactly how I would want runtime services to behave.

However:

```java
FlowResume.after(event, previouslyExecutedState)
```

may fail under `PresetInjectedFields.FAIL` because the prior execution's injected fields are still populated.

That distinction deserves a prominent example in the Resume documentation:

| Resume source | Expected behavior |
|---|---|
| Freshly deserialized logical state | Inject dependencies normally |
| Previously executed live object | Existing dependencies count as preset |
| Hand-constructed state with mocks | Use an appropriate preset policy |
| Terminal resume | No injection |

The behavior is consistent, but a developer debugging an existing in-memory Flow may otherwise find it surprising.

---

## 6.2. Resume + Event Bus

An Event Bus is runtime infrastructure, not durable logical state.

After resuming:

- A new bus is needed.
- Previous pending `next()` calls no longer exist.
- Previous subscriptions may no longer exist.
- Previously queued events may not be recoverable.
- Outstanding poll operations must be reconstructed.

The `@Resumed` mechanism is the natural place for this.

```java
resumed.restore(
    () -> runtime.restoreSubscriptions(bus));
```

*Update:* with `@RuntimeStateSetup` (see 4.2), this runs in every execution, not only after a resume, which is
what a new bus needs either way:

```java
setup.ensure(SUBSCRIPTIONS,
    () -> runtime.restoreSubscriptions(bus));
```

However, there are three distinct concerns:

```text
Dependency injection:
    Obtain the external service

Runtime restoration:
    Re-establish the subscription

Logical recovery:
    Continue from the last processed update
```

They should remain distinct.

For durable event processing, the last processed update identifier belongs in logical Flow state. The bus itself does not provide durable delivery.

I would document explicitly:

> FlowEventBus provides asynchronous event multiplexing within a running Flow. It does not guarantee event replay across Flow restarts or resume operations.

That is not a deficiency in the bus; it is an important boundary.

---

## 6.3. Resume + Acyclic validation

As discussed in DAG-01, Resume effectively expands the set of allowable entry points.

This is the main conceptual inconsistency between the four features.

Acyclic validation and resume validation currently answer different questions:

```text
Acyclic validator:
    Can execution starting at the first step reach a cycle?

Resume validator:
    Does this step exist, and is the supplied event data valid?
```

Neither validator currently establishes a universal acyclicity guarantee for arbitrary resume entry points.

I would resolve this before advertising `acyclic = true` as a guarantee for all resumed executions.

---

## 6.4. Dependency Injection + Acyclic validation

Acyclic validation operates on declared Flower transitions and Flow factories.

An injected dependency can contain an engine reference and indirectly start another Flow, outside the statically visible factory graph.

For example:

```java
@State(init = Init.INJECTED)
WorkflowService service;
```

where:

```java
service.startAnotherWorkflow();
```

internally invokes Flower.

The validator cannot generally analyze arbitrary Java service implementations.

I would **not** attempt to solve this through bytecode inspection or restrictions on DI.

Instead, document the guarantee as applying to the Flower-declared transition and factory graph, not arbitrary Java code.

---

# 7. Regression assessment

Several recent changes deserve special attention when upgrading an existing application.

| Change | Potential compatibility impact |
|---|---|
| EventProfiles no longer inherited | Derived Flows may stop receiving previously inherited behavior |
| `@DisableDefaultEventProfiles` semantics | Existing configuration may require migration |
| Explicit DI profile attachment | Child Flows may require repeated declarations |
| Resume EventProfile validation | Older saved state may reference profiles no longer attached |
| `PresetInjectedFields.FAIL` | Reusing previously executed state may fail |
| Acyclic requirement inherited | Derived Flows introducing cycles may fail initialization |
| Terminal resume bypasses injection | Completed state may have absent runtime dependencies |

Most of these are deliberate behavior changes rather than bugs.

The one I would take particularly seriously is EventProfile attachment during application migration.

An application should not silently lose important lifecycle behavior such as metrics collection or persistence simply because a derived Flow was previously relying on inherited profile declarations.

The configurable unattached-state policy is useful here, especially during migration, but dropping saved profile state with a warning should be a conscious operational choice.

---

# 8. Performance and bottlenecks

## 8.1. Priority ranking

| Potential bottleneck | Happens when | Priority |
|---|---|---|
| Bus callback retention | Runtime, long-lived asynchronous sources | High |
| Stale polling waiters | Runtime, idle streams with repeated timeouts | High |
| Acyclic reachability sets | Initialization, large dependency graphs | Medium |
| Generic subtype candidate scans | Initialization, many registered Flows | Medium |
| DI profile re-resolution | Registration, many late profile additions | Medium-low |
| Reflection-based dependency getters | Flow creation | Low until measured |
| Recursive graph traversal | Very deep generated graphs | Low |
| Duration conversion overflow | Extreme input values | Low |

## 8.2. What I would not optimize yet

### Reflection in DI

Injected dependency getters are resolved ahead of time and invoked during Flow creation, not on every Step invocation.

Replacing `Method.invoke()` with method handles or generated bytecode is unlikely to be the first meaningful performance improvement.

Measure before changing it.

### Event Bus locking

A single lock is appropriate for the current ownership model.

The implementation has short critical sections and carefully avoids completing user futures under the lock.

Replacing it with a lock-free structure would significantly increase the complexity of cancellation, timeout, and delivery correctness.

I would avoid that unless contention measurements justify it.

### Resume builder allocations

These objects are not created on every transition.

The readability and correctness benefits outweigh any likely allocation cost.

---

# 9. Recommended additional tests

The existing suites are a good foundation. In particular, the resume event-suffix comparison strategy is valuable because it checks consistency against ordinary execution rather than implementing a second expected execution model.

The biggest missing confidence area is concurrent lifecycle behavior.

## 9.1. Event Bus

| Test | Expected result |
|---|---|
| Register the same completed future before consuming it | Defined, consistent duplicate semantics |
| Register/unregister one incomplete future repeatedly | No unbounded retained registration state |
| Drop a bus after unregistering an externally retained future | Bus becomes collectible |
| Cancel a pending result during delivery | Event remains available exactly once |
| Concurrent timeout, cancellation, and delivery | No lost or duplicated event |
| Poll repeatedly with `completeOnTimeout()` | No stale waiters |
| Register distinct equal future subclasses | Identity semantics preserved |
| Initialize adapter close to `Long.MAX_VALUE` | Deterministic overflow handling |
| Consumer re-enters the bus from completion callback | No deadlock or lost delivery |

For concurrency testing, I would favor deterministic barriers and the existing delivery hook rather than relying exclusively on probabilistic stress tests.

## 9.2. Acyclic validation

| Test | Expected result |
|---|---|
| Disconnected cyclic component | Matches explicitly selected acyclic contract |
| Resume into disconnected component | Cannot silently violate the selected guarantee |
| Disconnected dynamic child factory | Matches selected contract |
| Very deep step chain | Predictable initialization behavior |
| Large chain of child Flows | Measured initialization memory |
| Large number of unrelated registered Flows | Candidate-scan cost measured |
| Same generic child reached through different specializations | No incorrect cache reuse |
| Generic subtype admitted by factory parameter validation | Consistent acyclic candidate consideration |

## 9.3. Resume

These would be my highest-priority additions.

| Test | Expected result |
|---|---|
| Two concurrent resumes with identical FlowId | Exactly one execution acquires ownership |
| Concurrent resume while first DI getter is blocked | Second execution rejected |
| Concurrent terminal resumes with identical FlowId | Consistent ownership behavior |
| Resume immediately after `join()` | No scheduler-dependent rejection |
| Cancel a Flow while waiting for external work | Ownership corresponds to actual execution lifecycle |
| Old execution completes after replacement attempt | Cannot remove the new execution |
| Custom FlowId starts a child Flow | Supported or rejected at the API boundary |
| Polymorphic child Flow execution | Parent identity preserved |
| Resume after every event with DI | Expected dependencies available |
| Resume after every event with runtime restoration | Restoration happens before dependent work (now `@RuntimeStateSetup`: covered for fresh starts and resumes by `RuntimeStateSetupTest`) |

A particularly useful deterministic test for RES-01 would use a blocking DI getter:

```text
Thread A:
    Begin resume
    Enter DI getter
    Signal barrier
    Wait

Thread B:
    Attempt resume with identical ID

Expected:
    Thread B is rejected before invoking any getter

Thread A:
    Continue execution
```

This exposes the ownership race without depending on a narrow timing window.

## 9.4. Dependency Injection

| Test | Expected result |
|---|---|
| Failing second getter after successful first getter | Documented partial-injection behavior |
| Retry partially injected state under each policy | Predictable outcomes |
| Add conflicting default profile after registering many Flows | Complete configuration rollback |
| Concurrent execution using one shared profile | No cross-Flow state corruption introduced by the engine |
| Resume with preset Flow and EventProfile dependencies | Consistent preset policy |
| Terminal resume with throwing dependency getters | Getters never invoked |
| Generic inherited injected dependencies | Correct concrete resolution |
| Shared mutable generic dependency | Explicitly documented type-safety expectations |

---

# 10. Architectural recommendations

There are two architectural improvements I believe would provide considerably more value than adding more APIs.

## 10.1. Introduce an explicit execution lifecycle record

Currently, a considerable amount of execution identity and ownership is represented indirectly through `CompletableFuture` instances.

With Resume, that abstraction is beginning to carry too many responsibilities.

I would consider an internal structure along these lines:

```java
final class FlowExecution<T> {
    final FlowId id;
    final CompletableFuture<T> completion;

    // Internal execution lifecycle and ownership.
}
```

Conceptually:

```text
RESERVED
    ↓
CREATING
    ↓
RUNNING
    ↓
FINALIZING
    ↓
COMPLETED / FAILED
    ↓
RELEASED
```

This does not necessarily require adding a public state machine or a public execution-management API.

It would centralize:

- Identity reservation.
- Active lookup.
- Initialization failure.
- Execution completion.
- Cancellation.
- Finalization.
- Completion caching.
- Identity release.

This would address several findings together rather than applying isolated fixes.

## 10.2. Establish a precise definition of Flower's guarantees

Flower has a valuable emphasis on static validation.

It would benefit from clearly separating guarantees into three categories.

| Phase | Guarantees |
|---|---|
| Registration / initialization | Structural correctness, parameter compatibility, dependency wiring, declared graph constraints |
| Execution | Event ordering, state updates, execution ownership, exception propagation |
| Application responsibility | External side effects, dependency thread safety, runtime reconstruction, durable event replay, idempotency |

This becomes particularly important now that the engine supports arbitrary resume points, external dependency providers, and asynchronous event sources.

---

# 11. Suggested implementation roadmap

## Phase 1 — Correctness blockers

| Priority | Work | Estimated complexity |
|---|---|---|
| 1 | Atomic execution identity reservation | Medium |
| 2 | Ownership-aware completion and cleanup | Medium |
| 3 | Separate execution lifecycle from client future cancellation | Medium-high |
| 4 | Preserve child identity during polymorphic dispatch | Low |
| 5 | Resolve custom FlowId support | Low-medium |

I would treat the first three as one cohesive change.

## Phase 2 — Event Bus hardening

| Priority | Work | Estimated complexity |
|---|---|---|
| 1 | Detachable registration callbacks | Medium |
| 2 | Define queued duplicate semantics | Low-medium |
| 3 | Clean up normally completed poll waiters | Low |
| 4 | Identity-based future tracking | Low |
| 5 | Sequence overflow handling | Low |

## Phase 3 — Graph guarantees and scalability

| Priority | Work | Estimated complexity |
|---|---|---|
| 1 | Define acyclic semantics for arbitrary resume entry points | Design decision |
| 2 | Validate required disconnected components | Low-medium |
| 3 | Cache raw subtype candidate lists | Medium |
| 4 | Benchmark generic graph initialization | Medium |
| 5 | Optimize reachability representation if justified | Medium |

## Phase 4 — DI and usability improvements

| Priority | Work | Estimated complexity |
|---|---|---|
| 1 | Improve Resume + DI examples | Low |
| 2 | Document shared runtime restoration requirements | Low |
| 3 | Reduce unnecessary profile re-resolution | Low-medium |
| 4 | Evaluate two-phase runtime injection | Medium |
| 5 | Establish cross-feature compatibility benchmarks | Medium |

---

# 12. Final assessment

The four additions form a coherent model:

```text
               Dependency Injection
                        │
                        ▼
               Runtime dependencies
                        │
                        ▼
Acyclic validation ──► FLOW ◄── Resume
                        │
                        ▼
                   Event Bus
                        │
                        ▼
              Asynchronous sources
```

They address four different and complementary concerns:

| Feature | Responsibility |
|---|---|
| Dependency Injection | Where execution dependencies come from |
| Acyclic validation | Which declared execution paths are permitted |
| Resume | Where execution begins or continues |
| Event Bus | What asynchronous input execution waits for |

That separation is good. None of these features needs to be fundamentally redesigned.

My strongest recommendation is to **pause further expansion of the execution API until execution ownership and cancellation semantics are hardened**. Resume introduces the ability for independently initiated executions to claim the same identity, and the existing future-based lifecycle management does not adequately protect that invariant.

After that, I would address Event Bus retention, clarify the acyclic guarantee, and leave most of Dependency Injection as it is.