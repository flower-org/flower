Flower
========

Flower is a lightweight workflow engine.

[Introduction](#introduction)

[Programming model: procedural style, concurrent execution](#programming-model-procedural-style-concurrent-execution)

[Example: "Hello world" flow](#example-1-hello-world-flow)

[Example: Initializing Flower and running an instance of "Hello world" flow](#example-2-initializing-flower-and-running-an-instance-of-hello-world-flow)

[Printing a Flow diagram](#printing-a-flow-diagram)

[Flows and Steps](#flows-and-steps)

[Step Function and Transit Function](#step-function-and-transit-function)

[Flow and Function names](#flow-and-function-names)

[Flow State](#flow-state)

[Functions and parameters](#functions-and-parameters)

[Parameter passing: defaults](#parameter-passing-defaults)

[Reusing Transit Functions](#reusing-transit-functions)

[Global Functions and Global Function Calls](#global-functions-and-global-function-calls)

[Events and Event Concurrency](#events-and-event-concurrency)

[Dependency Injection](#dependency-injection)

[Startup validation and Step references](#startup-validation-and-step-references)


## Introduction

Flower as a library provides a set of Java Annotations with interpreter (Flower Engine) that allow to define program structure in the form of Flows.
Flower is based on JDK `CompletableFuture`s https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/concurrent/CompletableFuture.html.

The idea behind Flower is to implement a model that can be used for better structuring of complex, multi-step processes. Such processes typically have plenty of logic related to reiterating, retrying, throttling, waiting, delaying, analyzing failures and trying again; going back a step or two, or handling reaching a state at which it's best to roll back everything that has been done prior.

Workflows of this kind are common to many different fields - they can be found in management of clusters, large horizontally scalable systems, in environments with many components each of which can fail at any time and no link or connection or service can be considered 100% reliable. Unsurprisingly, we also find quite a few examples of such logic in the space of platform integrations, where each service provider has its own complex systems with their own rules and our goal is to put them together and accommodate for all potential special cases, including, but not limited to aggressive throttling, changes of throughput and latency at different times of day or different days, and simply random network issues, so that everything works in the most reliable fashion and any problem is next to invisible, according to our customer's user experience.

Flower was designed with this in mind and offers a model that allows to define complex Flows made of large number of Steps, easily manipulate transitioning between Steps, analyze execution results and errors and react accordingly, implement retrial strategies like exponential wait, etc. The core idea of this model is to decouple work logic of Step from logic of analysis of the results of Step's execution and the structure of transitions between Steps in a Flow; on the other hand allowing to implement and run subtasks as child Flows. 

On top of that, Flower programming model presents other noteworthy properties:
- Execution structure of a Flow is clearly outlined and can be automatically visualized as a directed graph;
- Operating state for each Flow, as well as Inputs and Outputs for each Function are well defined, providing better readability and testability;
- Child Flows allow to define parallel branches and trees of execution without sacrificing the overall clarity of visualizable execution structure;
- Flow Inheritance and support for Java generics allow to easily slice/dice and create variations of existing Flows for better versatility;
- Event Profiles feature provides means to program Flow execution control routines, like automated logging, metrics collecting; and can be used for less standard tasks - Flow state persistence, etc.;
- Completely non-blocking execution model, based on CompletableFutures;
- Can support large number of parallel Flows, all of them executing on a limited number of threads in a ThreadPool;
- Flow sleep/execution delays are trivial with Transition feature without blocking any threads;
- No boilerplate required to wait for Future completion and extract outputs;

It's important to note, that while Flower model does not prohibit distributed execution on a cluster of machines, the current version of Flower Engine is implemented as a lightweight library that doesn't provide clustering features out of the box, and it's not in our current milestones. The reasons are that right now we're in the earliest phase in the development of technology that can grow into something much bigger, and the main goal is to prove beyond any doubt that the model works well for its purpose, and works well on what can be referred to as "micro-level", being used as a structuring layer on top of CompletableFutures for the class of tasks that are usually programmed directly with Futures, not in the last place because we have very good use cases to utilize Flower in this capacity. Should this effort prove successful, there would be no better incentive to make it clustered and horizontally scalable. This early phase is also important because what is emerging here can be viewed as a programming paradigm very different from anything else I've seen before, and the value of proving that it works as a concept can't be underestimated.

Some of my far-fetched thoughts and dreams of how Flower's model can change current architectural patterns when applied on a mesh scale can be found in Appendix. **TODO: Appendix with idea about replacing microservice architecture pattern**


## Programming model: procedural style, concurrent execution

Flower Flows read like procedural code: do this Step, look at the result, decide which Step goes next. Retries, waits, branches and loops are spelled out explicitly as Transitions between Steps, instead of being scattered across callbacks.

Under the hood, however, execution is fully concurrent and non-blocking:
- Every Step is a non-blocking stage executed on a shared scheduler, so thousands of Flows can run on a handful of threads. Waiting - for a `CompletableFuture` returned by a Step, or for a delayed Transition - doesn't occupy any thread;
- Steps of a single Flow Instance run one at a time, and they interact with Flow State only through declared parameters (`@In`, `@Out`, `@InOut`). Flow logic therefore needs no locks, even though everything around it runs concurrently;
- Cross-cutting logic - logging, metrics, persistence - lives in Event Profiles, with explicit rules about what blocks the Flow, what runs in parallel and what can update state (see [Events and Event Concurrency](#events-and-event-concurrency));
- Procedural and event-driven styles combine via `@EventBus`: a Step can register several things it waits for - child Flows, pushed messages, timers - and a later Step reacts to whichever of them happens first, much like `select` in Go or Tokio's `select!` in Rust, but at the level of a whole Flow and without blocking a thread (see [Flower engine parameters](#flower-engine-parameters)).

The one discipline this model requires is described in [Don't block inside Steps](#dont-block-inside-steps).


## Example 1: "Hello world" flow

We start with 2 code examples, so we can use the later as a reference. 
The first example is a simple Flow defined with Flower annotations. When an instance of this Flow is executed, it outputs (rather unexpectedly) "Hello world!".

     1 |  @FlowType(firstStep = "HELLO_STEP")
     2 |  public class HelloWorldFlow {  
     3 |    @State final String hello = "Hello";  
     4 |    @State String world;  
     5 |    
     6 |    @SimpleStepFunction  
     7 |    static Transition HELLO_STEP(@In String hello,  
     8 |                                 @Out OutPrm<String> world,  
     9 |                                 @StepRef Transition WORLD_STEP) {  
    10 |      System.out.print(hello);  
    11 |      world.setOutValue(" world!");  
    12 |      return WORLD_STEP;  
    13 |    }  
    14 |    
    15 |    @SimpleStepFunction  
    16 |    static Transition WORLD_STEP(@In String world,  
    17 |                                 @Terminal Transition END) {  
    18 |      System.out.println(world);  
    19 |      return END;  
    20 |    }
    21 |  }


## Example 2: Initializing Flower and running an instance of "Hello world" flow

In the following example we initialize Flower engine by registering HelloWorldFlow class, then get a corresponding `FlowExec` from Flower engine, create an instance of our Flow and run it. As the result of execution we can obtain the final state of our Flow instance:

     1 |  void testMe() throws ExecutionException, InterruptedException {
     2 |    Flower flower = new Flower();
     3 |    flower.registerFlow(HelloWorldFlow.class);
     4 |    flower.initialize();
     5 |    
     6 |    FlowExec<HelloWorldFlow> helloWorldExec = flower.getFlowExec(HelloWorldFlow.class);
     7 |    FlowFuture<HelloWorldFlow> flowFuture = helloWorldExec.runFlow(new HelloWorldFlow());
     8 |    
     9 |    HelloWorldFlow state = flowFuture.getFuture().get();
    10 |    assertEquals(state.hello, "Hello");
    11 |    assertEquals(state.world, " world!");
    12 |  }


## Printing a Flow diagram

`flower.getFlowExec(MyFlow.class).buildMermaidGraph(false)` returns the Flow's diagram as a ```` ```mermaid ```` block, which GitHub and most Markdown viewers render.

To print the diagram of any Flow, paste the following `main` into its class and run it: no edits or imports are needed. It prints the diagram to stdout, so `> MyFlow.md` saves it as a Markdown file.

```java
  public static void main(String[] args) {
    System.out.println(com.flower.engine.Flower.buildMermaidGraph(java.lang.invoke.MethodHandles.lookup().lookupClass()));
  }
```

`Flower.buildMermaidGraph(Class)` (or `buildMermaidGraph(Class, MermaidOptions)`) uses a temporary Flower, 
and registers the FlowType with `registerFlowWithDependencies`. That method is also available on its own:
Flower can only initialize a FlowType when everything it uses is registered, so it registers, recursively,
the FlowTypes, EventProfiles and Global Function containers referenced from the FlowType's annotations
(`@EventProfiles`, `@StepCall`, `@TransitCall`, `@EventCall`, `@FlowType(extendz)`, ...) and function parameter 
types (`FlowFactoryPrm<ChildFlow>`, `FlowRepoPrm<OtherFlow>`, ...). Types already registered are skipped, so 
it can be combined with the other `register` methods. Not discovered: default EventProfiles (registered with 
`registerEventProfile(type, true)`), DI profiles (instances registered with 
`registerDependencyInjectionProfile(...)`), and child Flows only known at runtime (a dynamic `@FlowFactory` 
with a type variable, e.g. `FlowFactoryPrm<FLOW>`). None of them is needed to draw the diagram: 
`buildMermaidGraph`'s temporary engine never runs Flows, so it skips binding `@State(init = Init.INJECTED)` 
fields to DI profiles (whereas on a real engine, register DI profiles before `registerFlowWithDependencies`).


## Flows and Steps

Flows consist of Steps. 
One of the Steps is marked as a `firstStep`, essentially becoming an entry point for our Flow. 

Each Step has 2 responsibilities: 
1) to execute custom logic related to the Step; 
2) to indicate which Step should execute after it (or terminate the Flow execution).

This gives us the basic picture of Flow execution - we run the Step that's defined as `firstStep`, and then follow the chain of Transitions, executing Step after Step until we reach terminal state.

From Java perspective, a FlowType is a class, and in its simplest form a Step is represented as a static function of that class, which returns a special `Transition` object. The class is annotated as `@FlowType`, and first Step is defined by specifying its name in annotation's element `firstStep`.
In our "HelloWorld" flow it looks like this:

    @FlowType(firstStep = "HELLO_STEP")

The simplest way to mark a static method of a Flow as its Step would be to annotate the method with `@SimpleStepFunction`. Please note, that in this case the method must return either `Transition` or `CompletableFuture<Transition>`, which is required due to the 2nd responsibility of a Step - to define which Step should execute after it.
Name of a Step can optionally be specified in annotation, otherwise Flower gets corresponding method name via reflection and uses that string as Step's name. 


## Step Function and Transit Function

As it was mentioned earlier, Step as an entity has 2 responsibilities, and it's not ideal when it's represented as a single `@SimpleStepFunction`. To address this problem, it's possible to define a Step as a pair of functions - `@StepFunction` and `@TransitFunction`.
Here's an example of how a `HELLO_STEP` function from [example 1](#example-1-hello-world-flow) can be split:

     1 |  @StepFunction(transit = "HELLO_TRANSIT")
     2 |  static void HELLO_STEP(@In String hello,
     3 |                         @Out OutPrm<String> world) {
     4 |    System.out.print(hello);
     5 |    world.setOutValue(" world!");
     6 |  }
     7 |
     8 |  @TransitFunction
     9 |  static Transition HELLO_TRANSIT(@StepRef Transition WORLD_STEP) {
    10 |    return WORLD_STEP;
    11 |  }
    
In this case `@TransitFunction` will be executed right after `@StepFunction` (i.e. if Step function returns a `CompletableFuture`, after that Future completes). The main reason for implementing this split is to provide a mechanism to reuse both parts, importantly - Transitioner part. We'll discuss this in further detail after function parameters are covered, in section [Reusing Transit Functions](#reusing-transit-functions).

### Don't block inside Steps

All Functions run on Flower's scheduler, which is shared by all Flows and typically has only a few threads. A Function that blocks - `Thread.sleep(...)`, `Future.get()`, synchronous I/O, waiting on a lock - holds one of those threads, and with it every other Flow that could have run on it.

Instead, when a Step needs to wait:
- return a `CompletableFuture` (e.g. from an asynchronous client) - the Flow continues when it completes;
- to wait for a period of time, return a delayed Transition (`transition.setDelay(Duration)`);
- to wait for whichever of several events happens first, register them on the Flow's `@EventBus` and wait on `next()`;
- if blocking code can't be avoided, run it on a separate executor and return the resulting `CompletableFuture`; `@Exec` can be used to continue on Flower's executor afterwards.

The same applies to Event Functions, which also run on Flower's scheduler. Note that `BLOCKING`, `SYNCHRONIZED` and `FINALIZER` mean that the Flow waits for those Event Functions, not that they may block a thread.

**Blocked thread detection.** `new Flower()` and `new Flower(threadCount)` use a `TaskCheckingExecutor`, which helps to catch violations of this rule: a checker thread samples Flower's threads every second, and reports any thread that is running a task while being `BLOCKED`, `WAITING` or `TIMED_WAITING` (e.g. in `Thread.sleep(...)`, `Future.get()`, or waiting on a lock), with that thread's stack trace. By default reports are printed to stderr; a `CustomReporter`, a custom `TaskCheckHandler`, or a maximum task execution time (to also catch long-running tasks) can be configured via `TaskCheckingExecutor.builder()`, and the resulting executor passed to `new Flower(executor)`.

Its limitations:
- it only watches Flower's own threads of a `TaskCheckingExecutor`: with `new Flower(executor)` and any other executor, nothing is checked;
- it's sampling-based, so blocks shorter than the check interval (1 second by default) may go unnoticed;
- threads blocked in synchronous socket I/O are usually reported by the JVM as `RUNNABLE`, so they aren't detected, unless a maximum task execution time is configured;
- it only covers Flower's own Functions: callbacks that you attach to futures yourself (e.g. `future.thenApply(...)` inside a Step) run on whichever thread completes the future, outside of Flower's control.

Note that Flower always calls Step, Transit and Event Functions on its own scheduler, even when the previous stage was completed by another thread. E.g. if a Step Function returns a future completed by an asynchronous client's thread, its Transit Function still runs on Flower's scheduler, not on the client's thread - so the client's threads are never blocked by Flower Functions. This also holds across Flower engines: a Function of one engine never runs on another engine's thread.


## Flow and Function names

There are reasons to reference Flows and Functions in Flower. Examples of such references so far are identifying first Step in a Flow, e.g.:
`@FlowType(firstStep = "HELLO_STEP")`
or referencing a TransitFunction from StepFunction, e.g.:
`@StepFunction(transit = "HELLO_TRANSIT")`.

In the previous sections we didn't specify Flow and Function names explicitly, but it's not hard to do:
`@FlowType(name = "TEST_FLOW", ...)`
`@SimpleStepFunction(name = "HELLO_STEP", ...)`
`@StepFunction(name = "HELLO_STEP", ...)`
`@TransitFunction(name = "HELLO_TRANSIT", ...)`

Names in those annotations are optional, if they're not specified Flower is using reflection to assign names.
`@FlowType` - Java fully qualified class name, i.e. package.class;
`@SimpleStepFunction`, `@StepFunction`, `@TransitFunction` - Java method name.

Please note that Step Name is the same as `@SimpleStepFunction` or `@StepFunction` name.
For example, first step in a flow is defined by Step Name:
`@FlowType(firstStep = "HELLO_STEP")`


## Flow State

As you can see from our [example 2](#example-2-initializing-flower-and-running-an-instance-of-hello-world-flow) Line 7, method `FlowExec.runFlow(...)` as a parameter takes a Flow, an object, rather than its class. This relates to the fact that Flower engine executes objects: in Java we define FlowTypes as classes, and Flows are instances, or objects, of those classes.

To avoid confusion: we refer to the classes, annotated with `@FlowType`, as *FlowTypes*, and to objects of those classes as *Flows*, or *Flow instances* where that needs stressing. A FlowType that extends another through `@FlowType(extendz)` is a *FlowSubType* of it, and the FlowType it extends is its *FlowSuperType*. A *child Flow* is a Flow started by another Flow, its *parent Flow*.

Flow, being a Java class, defines a structure of fields that is common to every instance, or object of that Flow. In [example 1](#example-1-hello-world-flow) Line 3-4, you can see that Flow Fields are annotated with `@State`:

    @State final String hello = "Hello";  
    @State String world;  

This annotation means that given Flow Field is a part of Flow's State and as such can be injected *into and out of* parameters of functions related to its Flow. One example of such function related to a Flow is a `@SimpleStepFunction`.

What exactly "injected *into and out of*" means is explained in the section [Flow State parameters](#flow-state-parameters).

### State field initialization (null-safety check)

In `flower.initialize()` Flower checks, along every possible execution path of a Flow, that each `@In` / `@InOut` parameter that isn't `@Nullable` reads a State Field that is initialized at that point. For example, a Step that reads `@In Integer count` is rejected if there's a path to it on which `count` may still be `null`.

A State Field is treated as initialized from the start, when the Flow Instance is created, if it's not `@Nullable` and:
- it's `final` (e.g. `@State final String hello = "Hello";`), or
- it has a primitive type (`int`, `long`, `boolean`, etc.), which can't be `null`, or
- it's declared `@State(init = Init.INITIALIZED)`, or
- it's declared `@State(init = Init.INJECTED)`: filled by [Dependency Injection](#dependency-injection).

Otherwise, a State Field becomes initialized once a function on the path sets it through a mandatory `@Out` / `@InOut` parameter, or through `returnTo`.

`@State(init = Init.INITIALIZED)` is needed for non-final fields with an initializer, e.g. `@State(init = Init.INITIALIZED) Integer count = 0;`, because Java reflection can't see field initializers. It's a declaration that every Flow Instance has the field set when it's created (by an initializer or by every constructor). The declaration is verified when the Flow starts: if the field is `null`, the Flow fails right away with a clear error, rather than somewhere mid-flight. It can't be combined with `@Nullable`.

To read a field that may legitimately be `null`, use `@Nullable @In` or `@InOut NullableInOutPrm<...>` instead.

The same rules apply to EventProfile state (see [Events and Event Concurrency](#events-and-event-concurrency)); its declarations are verified when the EventProfile instance is created for a Flow.


## Functions and parameters

Going back to our [example 1](#example-1-hello-world-flow), you can see that our simple step functions `HELLO_STEP` and `WORLD_STEP` take a few parameters, and those parameters have annotations attached.
Let's discuss those annotations and their meaning.

### Flow State parameters

Flow state-related parameters allow function to interact with Flow state:

- **@In**: Input function parameter. Maps State field to a parameter. 
It means that we inject the current value stored in State Field to this parameter in our function; 

- **@Out**: Output function parameter. Maps output parameter to a State Field. 
It means that our function provides new value to update State Field with, after the function executed.
The corresponding function parameter must be of type `OutPrm<StateFieldType>`,  and allows to set output either as a value, or as a CompletableFuture (methods `setOutValue(...)` and `setOutFuture(...)`);

- **@InOut**: Combines the features of both `@In` and `@Out`, i.e. gives access to current value from State Field, and also allows to update the value of that State Field after the function executed.
The corresponding function parameter must be of type `InOutPrm<StateFieldType>`. To get the current value of State Field, use method `getInValue()`. Similarly to `OutPrm`, methods `setOutValue(...)` and `setOutFuture(...)` allow to update value of a State Field.

### Transitioner parameters

Parameters `@InRet` and `@InRetOrException` can only be used in `@TransitFunction`, while `@StepRef` and `@Terminal` can be used in both `@TransitFunction` and `@SimpleStepFunction`.

- **@InRet**: Injects a value returned by `@StepFunction` (`@TransitFunction` only);

- **@InRetOrException**: Injects a value returned by `@StepFunction` or an Exception if it occurred during execution of `@StepFunction` (`@TransitFunction` only);

- **@StepRef**: defines possible transition to a Step;

- **@Terminal**: defines possible transition to a Terminal state (Flow Instance terminates).

### Flower engine parameters

- **@Exec**: Injects Flower's own Executor (the Flow scheduler), e.g. to move execution back to a Flower thread. Can be used in any Function.
The corresponding function parameter must be of type `java.util.concurrent.Executor`.

- **@EventBus**: Injects the `FlowEventBus` of the current Flow instance. Each Flow instance has its own bus, shared by all its Step and Transit Functions for the whole lifetime of the Flow: e.g. one Step can `register(...)` futures and a later Step can wait for the first of them to fire with `next()`, or with `next(Duration timeout)`, which completes with an empty `Optional` if none fires in time (the timeout runs on Flower's scheduler; a future that fires later is delivered by the next call). The bus is only created for FlowTypes that use `@EventBus`.
Can be used in `@StepFunction`, `@TransitFunction` and `@SimpleStepFunction` (and Global Functions called from them), but not in Event Functions.
The corresponding function parameter must be of type `com.flower.eventbus.FlowEventBus`.

- **@RuntimeStateSetup**: Injects the runtime state setup (`RuntimeStateSetupPrm`) of the current Flow execution. Runtime state (connections, caches, subscriptions, non-`@Persist` fields) isn't saved, so every execution has to establish it, whether the Flow was started with `runFlow` or resumed with `FlowResumer.resume(...)` (see [Resuming a Flow from an Event boundary](#resuming-a-flow-from-an-event-boundary)): every execution starts with nothing set up, and functions set up what they need the same way in both cases. `ensure(setup)` starts `setup`, which returns a `CompletableFuture` that completes once the state is set up. It runs only if not done yet, never blocks, and returns a future to compose with: it's marked done only once the setup's future succeeds (so a failure is retried by the next call), and calls made while a setup is running don't start another one, but get a future that completes when the running one does, so they never see half-set-up state. Synchronous setup goes through `ensure` too, returning a completed future. `isDone()` tells whether it's done (e.g. for diagnostics; decide with `ensure`, which checks and sets up atomically), and `wasResumed()` tells whether this execution is a resume, e.g. for logical recovery. One instance per Flow execution, shared by all its Step and Transit Functions. `RuntimeStateSetupPrm.of(resumed)` creates a standalone one, e.g. to unit-test a Step Function.
Can be used in `@StepFunction`, `@TransitFunction` and `@SimpleStepFunction` (and Global Functions called from them), but not in Event Functions.
The corresponding function parameter must be of type `com.flower.conf.RuntimeStateSetupPrm`.

  A Flow can start, or be resumed, at any Step, so every Step that needs runtime state must be able to set it up. Keep runtime state in one holder object, created with the Flow state and passed as `@In`, and set it up through one helper that those Steps call:

  ```java
  @State final Runtime runtime = new Runtime(); // never null, even on resume; its contents are runtime-only

  @StepFunction(transit = "afterPlaceOrder")
  static CompletableFuture<Void> placeOrder(@In Runtime runtime, @RuntimeStateSetup RuntimeStateSetupPrm setup /* , ... */) {
    return ensureClient(runtime, setup).thenCompose(ignored -> runtime.client.placeOrder(/* ... */));
  }

  static CompletableFuture<Boolean> ensureClient(Runtime runtime, RuntimeStateSetupPrm setup) {
    // connect() returns a CompletableFuture: Step functions mustn't block
    return setup.ensure(() -> Client.connect().thenAccept(client -> runtime.client = client));
  }
  ```

  Once one setup succeeds, no other runs, so every `ensure` call must set up the same, complete runtime state. For independent parts of runtime state, use keys: `ensure(key, setup)` and `isDone(key)` track each key separately, so each Step sets up only what it needs, and a failing part doesn't block the others. Keys are compared with `equals`; use enum constants. The keyless methods use a default key, which is just one more key. A setup that depends on another key composes with it; such dependencies must be acyclic (if A's setup waits for B's and B's for A's, both wait forever):

  ```java
  enum RuntimeKey { CONNECTION, SUBSCRIPTION }

  static CompletableFuture<Boolean> ensureSubscription(Runtime runtime, RuntimeStateSetupPrm setup) {
    return setup.ensure(RuntimeKey.CONNECTION, () -> connect(runtime))
        .thenCompose(ran -> setup.ensure(RuntimeKey.SUBSCRIPTION, () -> subscribe(runtime)));
  }
  ```

The holder is initialized on creation, so it passes the 
[null-safety check](#state-field-initialization-null-safety-check) for every Step, and no `@Out` / `@InOut` 
is needed to set it up. Avoid separate runtime fields that an earlier Step initializes: the null-safety 
check assumes that Step ran, which isn't true for a Flow resumed past it. Use `@RuntimeStateSetup` for 
per-Flow transient state (subscriptions, open sessions, caches); shared, engine-wide dependencies (API 
clients, repositories, clocks) belong in [Dependency Injection](#dependency-injection), which fills 
`@State(init = Init.INJECTED)` fields automatically, on every start and resume, without a setup function.

The following parameters can be used only in `@StepFunction` and `@SimpleStepFunction`.

- **@FlowRepo**: Represents a reference to a Flow repository to query `FlowFuture`-s. 
The corresponding function parameter must be of type `FlowRepoPrm`.

- **@FlowFactory**: allows to run a child flow of a current flow. Similarly to `FlowExec` in [example 2](#example-2-initializing-flower-and-running-an-instance-of-hello-world-flow) the factory is created for a specific FlowType.
The corresponding function parameter must be of type `FlowFactoryPrm<FlowClass>`. 
Note: Flow Factory extends Flow Repo, so it can also be used to monitor the state of child flows.

WARNING: Please Do **NOT** use objects `FlowExec` or `Flower` directly inside Flows. As a result of such usage, the information about parent-child relationships in Flows will be lost. (Both information about possible child Flows in FlowTypes, and actual parent-child references in Flows). The latter would reduce available information about execution context for child Flows, while the former would make parent-child cycle detection and diagramming inefficient.
**TODO: @StepFunction(..., returnTo = "fromFlowerStr")**


## Parameter passing: defaults

Every function parameter has a name. Parameter names are used to map parameters in Global Function Calls, which we will discuss in section **TODO: ADD SECTION FOR GLOBAL FUNCTIONS AND CALLS**.
Similarly to [Flow and Function names](#flow_and_function_names), parameter names can be assigned explicitly in annotations, e.g.:
`@In(name = "hello, ...) String hello`

The following parameter annotations have other optional elements with default values:
- **@In**, **@InFromFlow**: 
	- from: from State field, defaults to Java parameter name;
- **@Out**: 
	- to: to State field, defaults to Java parameter name;
- **@InOut**: 
	- fromAndTo: from and to State field, defaults to Java parameter name;
- **@StepRef**:
	- stepName: name of a Step, defaults to Java parameter name.

The idea of those defaults is to keep our code concise and clean: for instance, if we've already defined a name for Java method parameter, then if possible we would like to avoid redefining it in annotation elements, implicitly assuming the same name for some annotation properties. The only good reason to explicitly set those properties would be in situations when an annotation element must be assigned some other value. As practice shows, default values suffice in vast majority of cases.
On top of that, when names of entities match - it makes referenced entities easier to find in the code.

Parameter annotation `@InFromFlow` is used in Event Functions to read Flow state, see [Events and Event Concurrency](#events-and-event-concurrency).

**TODO: IN / OUT / IN_OUT  ADD SECTION FOR TYPE COMPARISON? OR REFERENCE TO THAT SECTION?**


## Reusing Transit Functions

To illustrate some challenges connected to reusing Transition Functions let's get back to our "HelloWorld" flow, which has the following uncomplicated Flow structure.

```mermaid
graph LR
BEGIN --> HELLO_STEP
HELLO_STEP --> WORLD_STEP
WORLD_STEP --> END
```
We've previously shown the example of splitting our `HELLO_STEP` in two functions, in section [Step function and Transit Function](#step-function-and-transit-function). Now let's imagine that we want to split `WORLD_STEP` as well, and reuse the Transit Function (a.k.a. Transitioner).

It's not hard to split `WORLD_STEP` in a similar fashion:

     1 |  @StepFunction(transit = "WORLD_TRANSIT")
     2 |  static void WORLD_STEP(@In String world) {  
     3 |    System.out.println(world);  
     4 |    return END;  
     5 |  }
     6 |
     7 |  @TransitFunction
     8 |  static Transition WORLD_TRANSIT(@Terminal Transition END) {
     9 |    return END;
    10 |  }
    
But now we have a problem - as you can see from the diagram, `HELLO_STEP` transits to `WORLD_STEP`, and `WORLD_STEP` transits to `@Terminal` state. For that reason we have 2 different Transitioners:

     1 |  @TransitFunction
     2 |  static Transition HELLO_TRANSIT(@StepRef Transition WORLD_STEP) {
     3 |    return WORLD_STEP;
     4 |  }
     5 |
     6 |  @TransitFunction
     7 |  static Transition WORLD_TRANSIT(@Terminal Transition END) {
     8 |    return END;
     9 |  }
    
Having said that, both those Transit Functions perform the same exact logic (or absence of) and the only real difference between them is the parameter they're accepting. In practice, it's more likely that different Steps would transition to different next Steps, but very likely that said Steps will use the same general transition logic - which can range from something as simple as the above, to strategies like exponential waiting, or requesting some state from external services to make a decision between waiting or failing. Usually there are only a handful of strategies, and they are reused everywhere, so duplicating this logic by expressing everything as `@SimpleStepFunction` or multiple identical Transition Functions is clearly suboptimal.
 
To allow reuse of Transit Functions a feature called Transit Parameter Override was implemented. This is how the final version of the code would look for the example:

     1 |  @StepFunction(transit = "TRANSIT")
     2 |  static void HELLO_STEP(@In String hello,
     3 |                         @Out OutPrm<String> world) {
     4 |    System.out.print(hello);
     5 |    world.setOutValue(" world!");
     6 |  }
     7 |
     8 |  @TransitTerminalPrm(paramName = "WORLD_STEP")
     9 |  @StepFunction(transit = "TRANSIT")
    10 |  static void WORLD_STEP(@In String world) {  
    11 |    System.out.println(world);  
    12 |    return END;  
    13 |  }
    14 |
    15 |  @TransitFunction
    16 |  static Transition TRANSIT(@StepRef Transition WORLD_STEP) {
    17 |    return WORLD_STEP;
    18 |  }

As you can see, both Steps use the same Transitioner `TRANSIT`, and by default it transits to `WORLD_STEP`, but to `WORLD_STEP` doesn't want to transit to itself, it wants to transit to Terminal state, that's why it overrides a corresponding parameter of `TRANSIT` by using an additional annotation `@TransitTerminalPrm` (Line 8). The effect of the override is that when `TRANSIT` will be called in conjunction with Step `WORLD_STEP`, it will terminate the Flow Instance by transitioning to Terminal State.

The following Transit Parameter Overrides are available:
- **TransitInOutPrm**: overrides @InOut parameter in Transitioner with a different Flow Field;
- **TransitInPrm**: overrides @In or @InRet parameter in Transitioner with a different Flow Field;
	- **TODO: check if we can override @InRetOrException with this**
- **TransitInRetPrm**: overrides @In parameter in Transitioner with Step Function's return value;
	- **TODO: check if we can override @InRetOrException with this**
- **TransitOutPrm**: overrides @Out parameter in Transitioner with a different Flow Field;
- **TransitStepRefPrm**: overrides @StepRef or @Terminal parameter in Transitioner with a different Step Transition;
- **TransitTerminalPrm**: overrides @StepRef or @Terminal parameter in Transitioner with a Terminal state Transition;

and finally
- **TransitParametersOverride**: since we can't have more than one annotation of each kind on a method, this annotation structure allows us to override multiple Transitioner parameters of the same kind. The way it works can be seen from the code:

      @Retention(RetentionPolicy.RUNTIME)
      @Target({ElementType.METHOD})
      public @interface TransitParametersOverride {
        TransitInPrm[] in() default {};
        TransitOutPrm[] out() default {};  
        TransitInOutPrm[] inOut() default {};  
        TransitInRetPrm[] inRet() default {};  
        TransitStepRefPrm[] stepRef() default {};  
        TransitTerminalPrm[] terminal() default {};  
      }
      
This might look tricky, and definitely is trickier than I wish it would be, but the reason it's introduced is to allow Transitioner code reusability in situations when annotations overhead is reasonable and justified. Ideally, when we trade a few lines of Transit Override annotations vs dozens of lines in reusable Transitioner (perhaps, with complex logic).
There are ways to avoid using it altogether - for example extract Transition logic to a helper class, and use that method directly from the code of `@SimpleStepFunction`. However, that will make some Transitioner features unavailable - for example, auto-completing futures from StepFunction's `@Out`, `@InOut` and `@InRet`, or using `@InRetOrException` as a try-catch with multiple steps in a universal fashion. 
Later we will discuss Global Functions and Function Calls, and those features enable extended Transitioner reuse from different Flows, so one definitely might find a bit of value in Transitioner Parameter Override feature.
But, in the end, the best measure is always good sense, and I suggest you apply it every time there is a need to evaluate something that can potentially make your code less readable.


## Global Functions and Global Function Calls

The previous section mentioned Global Functions, and in the context of reusing Transitioners the benefit of being able to access common transit logic from any Flow is most obvious. While Transit Functions are a clear example of such need, the same can be true for some Step Functions. And given that, there doesn't seem to be a good reason to restrict reusing the logic from Event Functions, even though it's not likely that such reusability will be used often; just to extend the same model on all Functions. (We will discuss Event Functions later **TODO: ADD REF TO SECTION FOR EVENT PROFILES**).

Global Functions present the possibility to reuse the code fully by means of Flower, i.e. in a way that's not standard Java. There are a few reasons why such functionality was introduced in spite of the fact that all the powerful Java instruments are still available:
1) All Flower features like waiting for future completion in `@Out`, `@InOut`, `@InRet` or emulating try-catch logic in async execution with `@InRetOrException` will be available;
2) Step Functions can refer to Transit Functions just with 1 additional annotation element (minus TransitOverrides), e.g.: `@StepFunction(transit = "transit")`;
3) The Global Function Call structure is known to Flower and potentially can be used in Flow diagramming, etc.;
4) Makes Flower model more complete (super-far-fetched dreams about extending Flower model to other languages, enabling cross-language execution, or even serving as a foundation for some new programming paradigm).


## Events and Event Concurrency

Event Profiles allow to run additional logic - logging, metrics, persistence, etc. - at well-defined points of Flow execution, without mixing it into Flow logic.
An Event Profile is a class annotated with `@EventProfileContainer`, registered with `flower.registerEventProfile(...)` and bound to a Flow with `@EventProfiles({...})`. Its static methods annotated with `@EventFunction(types = {...})` are called on the following `EventType`s: `BEFORE_FLOW`, `BEFORE_STEP`, `BEFORE_STEP_ITERATION`, `BEFORE_EXEC`, `AFTER_EXEC`, `BEFORE_TRANSIT`, `AFTER_TRANSIT`, `AFTER_STEP_ITERATION`, `AFTER_STEP`, `AFTER_FLOW`, `FLOW_EXCEPTION`.
See [docs/events.md](docs/events.md) for diagrams of when each Event fires relative to engine actions.

An Event Profile's state (one instance per Flow) is created with its no-arg constructor (it may be private), 
or with a state factory: `registerEventProfile(type, () -> new MyProfile(store))`. Event Functions are static, 
so per-engine dependencies reach them through the profile's state: either via 
[Dependency Injection](#dependency-injection) (`@Inject` + `@State(init = Init.INJECTED)`, which works with 
`registerFlowWithDependencies` and re-injects supplied states on `FlowResumer.resume(...)`), or via a state 
factory setting a `@State final` field (useful when an extension wires private dependencies without exposing 
a DI profile, or when state construction needs arguments). A factory must return an instance of exactly that 
class, be thread-safe, and stay cheap: no I/O, no per-Flow resources to close. States given to `FlowResumer` 
bypass the factory; `newEventProfileState(type)` creates one the way the engine does (without running DI). 
Register a profile with a factory before `registerFlowWithDependencies` discovers it: the other way round fails 
with a duplicate registration.

     1 |  @EventProfileContainer(name = "Metrics")
     2 |  public class MetricsProfile {
     3 |    @State(init = Init.INITIALIZED) Integer stepCount = 0;
     4 |
     5 |    @EventFunction(types = EventType.BEFORE_STEP, concurrency = Concurrency.SYNCHRONIZED)
     6 |    static void countStep(@InOut InOutPrm<Integer> stepCount) {
     7 |      stepCount.setOutValue(stepCount.getInValue() + 1);
     8 |    }
     9 |
    10 |    @EventFunction(types = EventType.AFTER_FLOW)  // NON_BLOCKING by default
    11 |    static void report(@In Integer stepCount, @FlowInfo FlowInfoPrm flowInfo) { ... }
    12 |  }

Each Event Function has a `concurrency` that defines whether the Flow waits for it, and how it runs relative to other Event Functions:

| Concurrency | Blocks the Flow | Runs | Can update EventProfile state (`@Out`/`@InOut`) | Exception |
|---|---|---|---|---|
| `NON_BLOCKING` (default) | no | in parallel, on the Flow's scheduler | no | ignored |
| `BLOCKING` | yes | in parallel, on the Flow's scheduler | no | ignored |
| `SYNCHRONIZED` | yes | sequentially within its EventProfile | yes | ignored |
| `FINALIZER` | yes | sequentially, by `finalizerPriority`, after all other blocking Event Functions | yes | fails the Flow |

For every Event, Event Functions run in the following order:
1) All `NON_BLOCKING` Event Functions of all EventProfiles are started, and not awaited;
2) At the same time, all `BLOCKING` Event Functions are started in parallel;
3) For each EventProfile, once its `BLOCKING` Event Functions are done, its `SYNCHRONIZED` Event Functions run sequentially. Different EventProfiles proceed in parallel, since each of them only updates its own state;
4) Once all EventProfiles are done, `FINALIZER` Event Functions of all EventProfiles run sequentially, by `finalizerPriority` (see below);
5) The Flow resumes, unless a `FINALIZER` failed.

`FINALIZER` order is set with `finalizerPriority` on `@EventFunction` / `@EventCall`: lower runs first; any int, including negative ones. The default is `EventFunction.DEFAULT` (1); `EventFunction.FIRST` (`Integer.MIN_VALUE`) and `EventFunction.LAST` (`Integer.MAX_VALUE`) run before / after all others. Equal priorities run in order of EventProfile name, then Event Function name. E.g. an EventProfile that must see the result of all other `FINALIZER`s uses `finalizerPriority = EventFunction.LAST`. `finalizerPriority` applies to `FINALIZER`s only: setting it on other concurrencies fails at `initialize()`.

This applies uniformly to all EventTypes, including `AFTER_FLOW` and `FLOW_EXCEPTION`: the Flow's future completes only once their blocking Event Functions are done. A failing `AFTER_FLOW` `FINALIZER` fails the Flow (which then runs `FLOW_EXCEPTION` Event Functions); a failing `FLOW_EXCEPTION` `FINALIZER` is added as a suppressed exception to the Flow's exception.

Notes:
- Event Functions can't update Flow state. `@In`/`@Out`/`@InOut` refer to the EventProfile's own `@State`, and Flow state can be read with `@InFromFlow`;
- `@Out`/`@InOut` in `NON_BLOCKING` or `BLOCKING` Event Functions are rejected at `initialize()`;
- `FINALIZER`s can also read whole states, e.g. to persist a Flow: `@FlowState` (the Flow's state object, typed as the Flow's type or a supertype) and `@EventProfileStates` (`Map<Class<?>, Object>` of all EventProfile states). They're live objects, read-only by contract, and rejected at `initialize()` in other concurrencies (see [docs/events.md](docs/events.md#parameters));
- Parameters are read when the Event fires, so `NON_BLOCKING` and `BLOCKING` Event Functions don't see EventProfile state updates made by `SYNCHRONIZED`/`FINALIZER` Event Functions of the same Event;
- Mutable objects passed as parameters (collections, atomics, etc.) bypass these rules, and their thread safety is the user's responsibility;
- Exceptions marked as "ignored" above don't affect the Flow, but they're reported to the engine's `EventExceptionHandler` (see below).

#### Choosing a concurrency

`NON_BLOCKING` means fire and forget: the Flow doesn't wait for these Event Functions, so nothing orders them against 
later Events. That's the deal you accept by choosing it:
- they overlap with later Events: `NON_BLOCKING` Event Functions of Step 1 can still be running while those of 
Step 2 fire, and the same Event Function can run concurrently with itself (e.g. `AFTER_STEP_ITERATION` of a fast-looping Step);
- they finish in no particular order;
- nothing limits them: if a Step loops faster than its `NON_BLOCKING` Event Function finishes, calls pile up on the scheduler;
- they can outlive the Flow: still running after the Flow's future completes, or after the Flow was saved and continued elsewhere;
- mutable objects they read (e.g. a `HashMap` in Flow state that the Flow keeps changing) can change under them: 
iterating may throw `ConcurrentModificationException` or, worse, silently see inconsistent data.

If that's not what you want, don't use `NON_BLOCKING`:

| Need | Use |
|---|---|
| fast, observation-only (logging, metrics), order doesn't matter | `NON_BLOCKING` |
| done before the Flow moves on | `BLOCKING` |
| plus sequential within the EventProfile, can update the EventProfile's own state (not the Flow's) | `SYNCHRONIZED` |
| plus runs after all other blocking ones, in `finalizerPriority` order, and its failure fails the Flow | `FINALIZER` |

Note that `BLOCKING` Event Functions of the same Event still run in parallel with each other, so two of them touching 
the same mutable object can still race. `SYNCHRONIZED` Event Functions run one after another only within one 
EventProfile: those of different EventProfiles run in parallel, so they don't help if two EventProfiles share a mutable 
object.
Only `FINALIZER` Event Functions run one after another across all EventProfiles, in `finalizerPriority` order.

### Default EventProfiles

An EventProfile registered as default is attached to every Flow of the engine, without being listed in the Flow's `@EventProfiles`, e.g. for logging, metrics or persistence:

```java
flower.registerEventProfile(MetricsProfile.class, true);                           // default
flower.registerEventProfile(AuditProfile.class, true, () -> new AuditProfile(log)); // default, with a state factory
```

A Flow opts out of defaults with `@DisableDefaultEventProfiles`:

```java
@FlowType(firstStep = "start")
@DisableDefaultEventProfiles({MetricsProfile.class})     // the other defaults still apply
class QuietFlow { ... }

@FlowType(firstStep = "start")
@EventProfiles({AuditProfile.class})
@DisableDefaultEventProfiles(all = true)                 // no defaults; its own @EventProfiles still apply
class IsolatedFlow { ... }
```

At `initialize()`, a FlowType's EventProfiles are: the defaults, minus those disabled with `@DisableDefaultEventProfiles` (`value`, or `all = true`), plus its `@EventProfiles`. Disabling a profile that isn't a default of the engine has no effect, since defaults are per engine; listing a class that isn't an `@EventProfileContainer`, listing a profile in both annotations, or setting both or neither of `value` and `all`, fails `initialize()`. Neither annotation is inherited: a FlowSubType, `@FlowType(extendz = Parent.class)`, gets only the defaults and its own `@EventProfiles` / `@DisableDefaultEventProfiles`, so a FlowSubType that needs its FlowSuperType's profiles or disables repeats them. For the same reason, an abstract FlowType, which never runs, can't have either annotation, and gets no EventProfiles, not even defaults. `flower.getEventProfiles(flowType)` returns the result, after `initialize()`.

Defaults belong to one engine (one `Flower`), and must be registered before `initialize()`; `registerFlowWithDependencies` doesn't discover them.

### Event Function exceptions

Exceptions raised by `NON_BLOCKING`, `BLOCKING` and `SYNCHRONIZED` Event Functions don't affect the Flow, but they're reported to the Flower engine's `EventExceptionHandler`, together with context: Flow info, `EventType`, EventProfile, Event Function name and its concurrency (`EventFunctionFailure`). `FINALIZER` exceptions fail the Flow instead, and aren't reported to the handler.

By default (`EventExceptionHandler.LOGGING`) failures are logged at `WARNING` via `java.util.logging`, logger `com.flower.events`. A custom handler can be set per Flower engine, at any time:

     1 |  flower.setEventExceptionHandler(
     2 |      failure -> metrics.increment("flower.event.failure", failure.eventType().name()));

The handler is called on a Flower scheduler thread, so it should be fast and non-blocking. If the handler itself throws, its exception (with the original one attached as suppressed) is logged to `com.flower.events`, and otherwise ignored: it never affects the Flow or the remaining Event Functions.


## Dependency Injection

Shared, engine-wide objects (API clients, repositories, clocks, ...) reach Flows and EventProfiles through 
Dependency Injection, without Flow constructors or persistence. A DI profile is a type annotated with 
`@DependencyInjectionProfile` (often an interface), whose `@DependencyInjectionState` getters provide 
dependencies by State name. One instance per profile type is registered per engine, so production code 
registers a real implementation and tests a mock. For a complete, runnable example with imports, see the 
[DI quick start](docs/dependency-injection.md#quick-start).

     1 |  @DependencyInjectionProfile
     2 |  public interface KucoinDeps {
     3 |    @DependencyInjectionState KucoinClient getKucoinClient();   // provides "kucoinClient"
     4 |  }
     5 |
     6 |  @FlowType(firstStep = "PLACE_ORDER")
     7 |  @Inject(KucoinDeps.class)
     8 |  public class SellDownFlow {
     9 |    @State(init = Init.INJECTED) KucoinClient kucoinClient;      // filled when the Flow is created
    10 |    ...
    11 |  }
    12 |
    13 |  flower.registerDependencyInjectionProfile(KucoinDeps.class, new RealKucoinDeps());
    14 |  flower.registerFlowWithDependencies(SellDownFlow.class);
    15 |  flower.initialize();

Register DI profiles before the Flows and EventProfiles that use them: wiring errors (no provider, several 
providers, wrong type) fail the registration call. Getters are called later, when `runFlow` or a non-terminal 
`resume` creates the execution instance, not by Java constructors or registration. Default DI profiles 
(`registerDependencyInjectionProfile(type, instance, true)`) and `@DisableDefaultDependencyInjection` work like 
default EventProfiles, see [Default DI profiles](#default-di-profiles); an EventProfile gets its own `@Inject`, 
not its Flow's.

Injected fields are read like any State field (`@In`, `@InFromFlow`), but can't be written with `@Out`, `@InOut` 
or `returnTo`. A field already set when the Flow is created fails it by default, see `setPresetInjectedFields`. 
Injected fields can't be persisted; they are filled again when execution resumes, except after the terminal 
`AFTER_FLOW` / `FLOW_EXCEPTION` boundaries.

Getters must be cheap, non-blocking and thread-safe, returning dependencies managed outside the Flow, never 
acquiring per-Flow resources that need cleanup: injection isn't transactional, and a Flow failing while it's 
created fires no Events. See the [DI guide](docs/dependency-injection.md) for aliases, inheritance, 
EventProfiles, test overrides, failures and persistence. When migrating, replace `@State(initialized = true)` 
with `@State(init = Init.INITIALIZED)`; a plain `@State` is unchanged.

### Default DI profiles

A DI profile registered as default is attached to every Flow and EventProfile of the engine, without being 
listed in their `@Inject`, e.g. for a clock, a metrics registry or an application-wide client:

```java
flower.registerDependencyInjectionProfile(ClockDeps.class, () -> clock, true);  // default
```

A Flow or EventProfile opts out of defaults with `@DisableDefaultDependencyInjection`:

```java
@FlowType(firstStep = "start")
@DisableDefaultDependencyInjection({ClockDeps.class})    // the other defaults still apply
class FixedClockFlow { ... }

@FlowType(firstStep = "start")
@Inject({KucoinDeps.class})
@DisableDefaultDependencyInjection(all = true)           // no defaults, even later ones; its own @Inject still applies
class IsolatedFlow { ... }
```

A type's DI profiles are: the defaults, minus those disabled with `@DisableDefaultDependencyInjection` (`value`, 
or `all = true`), plus its `@Inject`. The rules match default EventProfiles: defaults are per engine, disabling 
a profile that isn't a default has no effect, the annotations aren't inherited (a FlowSubType gets the defaults,
which can provide the fields it inherits), and abstract FlowTypes get no DI profiles, not even defaults. Each type
is configured separately: disabling a default on a FlowType doesn't disable it for its EventProfiles. Unlike
EventProfiles, wiring is checked when types are registered, not in `initialize()`.

A default counts like any attached profile: if it and another attached profile provide the same injected name, 
registration fails, whatever their order; disable the default on that type. Listing a default in `@Inject` is 
allowed and attaches it once. Registering a default after Flows or EventProfiles re-checks all of them, and is 
rolled back if it would break one. Defaults must be registered before `initialize()`; 
`registerFlowWithDependencies` doesn't discover them. See 
[Default DI profiles](docs/dependency-injection.md#default-di-profiles) in the DI guide.

## Resuming a Flow from an Event boundary

A Flow can be put together by hand and started right after any Event, e.g. to debug a Step from a given state, or to resume a saved Flow. "After" is exclusive: that Event's Event Functions don't run, for any EventProfile; everything that follows it runs as in a normal run, including `AFTER_FLOW` / `FLOW_EXCEPTION`.

     1 |  FlowFuture<OrderFlow> future = flower.getFlowResumer(OrderFlow.class).resume(
     2 |      FlowResume.after(EventType.AFTER_STEP_ITERATION, orderFlowState)
     3 |          .step("PLACE_ORDER")                          // the current Step
     4 |          .nextStep("WAIT_FILL", Duration.ofSeconds(5)) // its decided Transition, with the remaining delay
     5 |          .eventProfileState(metricsState)              // optional; other EventProfiles get fresh instances
     6 |          .flowId(flowId)                               // optional; default: a new FlowId
     7 |          .build());

All `EventType`s are supported. Besides the state, each needs exactly the data to continue from there:

| After | Needs | Runs next |
|---|---|---|
| `BEFORE_FLOW` | - | `BEFORE_STEP` of the first Step |
| `BEFORE_STEP`, `BEFORE_STEP_ITERATION`, `BEFORE_EXEC` | `step` | the next Event of that Step, or its Step Function |
| `AFTER_EXEC`, `BEFORE_TRANSIT` | `step`; the Step Function's result: `stepReturnValue` (default null) or `stepException` (only if the Transit Function catches it). For a Simple Step: its Transition (`nextStep` / `terminal`) instead | `BEFORE_TRANSIT` / the Transit Function |
| `AFTER_TRANSIT`, `AFTER_STEP_ITERATION` | `step`; Transition | `AFTER_STEP_ITERATION` / [`AFTER_STEP`], delay, next Step or `AFTER_FLOW` |
| `AFTER_STEP` | `step`; a Transition that leaves the Step | delay, then `BEFORE_STEP` of the next Step, or `AFTER_FLOW` |
| `AFTER_FLOW` | - | nothing: the Flow completes with the given state |
| `FLOW_EXCEPTION` | `flowException` | nothing: the Flow fails with it |

`resume(...)` throws `IllegalArgumentException` if the data doesn't fit the FlowType and the Event: an unknown Step, missing or extra data, a step exception for a Transit Function that doesn't catch exceptions, an EventProfile not attached to the Flow, or a FlowId that is already running. See `FlowResume` for details. "Attached" refers to the Flow's actual FlowType: `resume` passes the state of a FlowSubType (`@FlowType(extendz)`) on to the FlowSubType's resumer, and since EventProfiles aren't inherited, the given EventProfile states must be among `getEventProfiles(state.getClass())`, not those of the type the resumer was obtained for.

To tolerate states of EventProfiles that aren't attached (e.g. saved before an `@EventProfiles` change), call `flower.setUnattachedEventProfileStates(UnattachedEventProfileStates.WARN)`: `resume` then drops them, logging a warning on `UnattachedEventProfileStates.LOGGER` (java.util.logging, `com.flower.resume`), and resumes the Flow. The default, `FAIL`, throws as above. Either way, `FlowResume.eventProfileState(...)` rejects objects whose class isn't annotated with `@EventProfileContainer`, including subclasses of EventProfiles.

A resumed execution, like a fresh one, starts with no runtime state set up, so its Step and Transit Functions 
set it up with `@RuntimeStateSetup` (see [Flower engine parameters](#flower-engine-parameters)) the same way as 
in a normal run; `wasResumed()` is true. `FlowResumer.start(flowId, state, eventProfileStates, delay)` is a normal start
instead, from given states and with a given FlowId, e.g. of a Flow stored before it ever ran: nothing is skipped,
`BEFORE_FLOW` fires, Dependency Injection runs, and `wasResumed()` is false. Non-terminal resumes also run [Dependency Injection](#dependency-injection) on the supplied
Flow state and EventProfile states (fresh or supplied), so leave `@State(init = Init.INJECTED)` fields `null` 
on hand-crafted or restored states under the default `PresetInjectedFields.FAIL` policy; resumes after 
`AFTER_FLOW` or `FLOW_EXCEPTION` skip execution and injection.

### Uses

- **Persist / resume.** The building block for Flow persistence: a saved Flow (its state, EventProfile states, current Step and decided Transition) is resumed from the Event it was saved after, after a restart or on another executor. Flower only resumes; saving, storage and ownership live outside the engine, in [flower-persistence](https://github.com/flower-org/flower-persistence) (see its [design](https://github.com/flower-org/flower-persistence/blob/main/docs/persistence.md)).
- **Manual intervention.** An operator can take a stuck or failed Flow, fix its state, and continue it from a chosen point: re-run a Step (resume after `BEFORE_EXEC`), skip a Step or force a different path (resume after `AFTER_STEP` with another `nextStep`), continue after work done by hand outside the system, or end the Flow (resume after `AFTER_STEP` with `terminal()`).
- **Debugging.** Reproduce a problem from the state it happened in, starting right before the failing Step or Transit Function, without running the Steps before it (and their calls to external systems).
- **Testing.** Test a single Step, Transit Function or Event Function from a crafted state, including states that are hard to reach by running the Flow from the start, e.g. a given iteration of a loop, or a caught step exception (resume after `AFTER_EXEC` with `stepException`).
- **Upgrades and migrations.** Move a running Flow to a new version of the code, or to another engine, by recreating it there at the point it reached.

Keep in mind that Flower trusts the given data beyond the checks above. The state must be consistent with the point you resume from, and nothing that comes before that point runs: its side effects don't happen, and its state updates are whatever the given state says. When resuming re-runs a Step that already ran, its side effects happen again, so such Steps should be idempotent.


## Startup validation and Step references

Steps and Transit Functions are referenced by name, as strings: `@FlowType(firstStep = "...")`, `@StepFunction(transit = "...")`, and `@StepRef` step names (the parameter name by default). All such references, as well as parameter types, state field initialization along execution paths, etc., are validated in `flower.initialize()`, so a broken reference fails at startup, not in the middle of a Flow.
FlowTypes that must behave as DAGs can additionally set `@FlowType(acyclic = true)` (inherited by FlowSubTypes): `flower.initialize()` then rejects any reachable Step cycle, any reachable `@FlowFactory` call to a non-acyclic or dynamic child Flow (including registered FlowSubTypes), and any cycle in the Flow call graph.
However, it's not a compile-time check: e.g. renaming a Step method in an IDE doesn't update strings that refer to it. The recommended practice is to have a unit test that registers all FlowTypes and calls `initialize()`, which catches all such problems in CI:

     1 |  @Test
     2 |  void flowsAreValid() {
     3 |    Flower flower = new Flower();
     4 |    flower.registerFlow(HelloWorldFlow.class);
     5 |    flower.initialize();
     6 |  }

If any registered FlowType or EventProfile uses [Dependency Injection](#dependency-injection), register
DI profile instances (lightweight stubs suffice) before registering the types: registration and `initialize()` 
validate DI wiring without calling getters.

### Configuration validators

Libraries built on Flower (persistence, auditing, application-specific annotation conventions, mandatory 
monitoring profiles, ...) can add their own startup checks without Flower knowing about them, by registering a 
`FlowerConfigurationValidator` before `initialize()`:

     1 |  flower.registerConfigurationValidator(configuration -> {
     2 |    for (Class<?> flowType : configuration.getFlowTypes()) {
     3 |      if (!Modifier.isAbstract(flowType.getModifiers())
     4 |          && !configuration.getEventProfiles(flowType).contains(AuditProfile.class)) {
     5 |        throw new IllegalStateException("Flow isn't audited: " + flowType.getName());
     6 |      }
     7 |    }
     8 |  });
     9 |  flower.initialize();

Validators get a read-only `FlowerConfiguration` with the effective, resolved configuration: all registered
FlowTypes (including dependencies) and each FlowType's effective EventProfiles. They run inside `initialize()`, in
registration order, after Flower's own validation, and before the engine can run Flows: if one throws, 
`initialize()` fails with its exception, and `getFlowExec`, `getFlowResumer`, `getFlowTypes` and 
`getEventProfiles` keep throwing `IllegalStateException`, so no Flow can run with a rejected configuration. The 
same applies when Flower's own validation fails.

`initialize()` is one-shot, and freezes the engine's structure as soon as it's called: registering FlowTypes,
EventProfiles, Global Functions, DI profiles or validators afterwards fails, also while it's in progress (e.g. 
from a validator) or after it has failed, and so does a second `initialize()`. A failed engine can't be fixed; 
create a new one. Runtime policies (`setEventExceptionHandler`, `setPresetInjectedFields`, ...) can still be 
changed at any time.

Possible future improvements (not implemented):
- an annotation processor that performs the same validation at compile time;
- an annotation processor that generates constants for Step and Transit Function names (similar to JPA metamodel), so that renames break compilation.




More on Functions - transitions, delays, also passing future in @Out, future in return value, returnTo
Flow Inheritance
Event Profiles
Child Flows
Type System / Generics

---

# Note on Flow state updates in the execution process

TLDR: if step execution raises an exception, we update state partially.

There are two ways of looking at the flow state in presence of exceptions problem.

1) Allow partial state updates. This means that if Step assigned some Out parameters etc., and then raised 
an Exception, all the changes to the Flow that happened before the exception state will be applied.
This is a discrete way of thinking that applies to programming in general, and is arguably a natural way to 
think about execution and assignment of values. 
2) All state updates related to Step processing must be idempotent. I.e. if Step assigned some 
Out parameters etc., and then raised an Exception, none of those changes should be applied to the Flow state.
This allows for a rather clean execution, in which the state of the flow is always updated in a transactional fashion, 
and if the Step execution fails for whatever reason. 

While 2 looks nice on the paper, in practice of using Flower with Java there are significant problems that
are related to implementation of this approach.
- First and foremost, it's the fact that apart from Flow state, each field in the Flow can potentially have its 
own state (the plainest example would be collections). Thus, in order to implement the approach (2) cleanly, we
will have to ensure that transactional state updates are somehow implemented for all the Fields of the state.
It could theoretically  be done by mandating all Fields to implement some complicated transactional entity 
interface, which would add an unbearable amount of complexity to the framework.
Another way of doing it would be mandating the whole Flow to be serializable. Then it would be possible to roll 
back the entire Flow state to the previous "save point", thus cancelling "local" changes.
While this requirement by itself is not unreasonable, and in fact will be mandatory in Flower extensions related 
to Flow State persistence to support distributed execution, as such, mandating it at the base/local execution 
level seems to adding unnecessary complexity at the simplest levels of the framework where it's not needed and 
probably will not be appreciated.

- Secondly, with built-in quasi-try-catch constructs in Transit Functions, we already are faced with the problem
of partial output from the Step. And we already are taking care of it on the level of Flower NullAway, 
considering the output from such steps as non-initializing.
In this way, it makes sense to let it behave just like the normal try-catch block would, and keeping whatever
state updates were done by the Flow state prior to the exception.

- Finally, we note that with this approach it's still possible to emulate "idempotent behavior" manually, 
if desired.

---