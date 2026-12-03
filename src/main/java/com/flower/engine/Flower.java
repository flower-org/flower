package com.flower.engine;

import com.flower.conf.EventExceptionHandler;
import com.flower.conf.FlowExec;
import com.flower.conf.FlowResume;
import com.flower.conf.FlowResumer;
import com.flower.conf.FlowerEngine;
import com.flower.engine.configuration.FlowConfigurationRepo;
import com.flower.engine.runner.FlowRunner;
import com.flower.executor.TaskCheckingExecutor;
import java.util.concurrent.ScheduledExecutorService;

public class Flower implements FlowerEngine {
  // TODO: does this belong to FlowConfigurationRepo
  public void registerTransitFunctions(Class<?> transitFunctionType) {
    throw new UnsupportedOperationException();
  }

  // TODO: implement?
  // TODO: What's that about?
  private boolean implicitStateAllowed = false;

  // -------------------------------------------

  private final ScheduledExecutorService scheduler;
  private final FlowConfigurationRepo flowConfigurationRepo;
  private final FlowRunner flowRunner;

  /**
   * Creates an engine backed by {@code scheduler}. Enable remove-on-cancel on a custom
   * {@link java.util.concurrent.ScheduledThreadPoolExecutor} so cancelled {@link
   * com.flower.eventbus.FlowEventBus#next(java.time.Duration)} timeouts are purged immediately.
   */
  public Flower(ScheduledExecutorService scheduler) {
    this.scheduler = scheduler;
    flowConfigurationRepo = new FlowConfigurationRepo();
    flowRunner = new FlowRunner(flowConfigurationRepo, scheduler);
  }

  public Flower(int threadCount) {
    this(TaskCheckingExecutor.builder().corePoolSize(threadCount).build());
  }

  public Flower() {
    this(1);
  }

  /**
   * Sets the handler for exceptions raised by NON_BLOCKING, BLOCKING and SYNCHRONIZED Event
   * Functions, which otherwise don't affect the Flow. Defaults to {@link
   * EventExceptionHandler#LOGGING}. Can be changed at any time.
   */
  public void setEventExceptionHandler(EventExceptionHandler handler) {
    flowRunner.getEventExceptionReporter().setHandler(handler);
  }

  public void registerFlow(final Class<?>... flowTypes) {
    for (Class<?> flowType : flowTypes) {
      flowConfigurationRepo.registerFlowType(flowType);
    }
  }

  // TODO: Global function containers can't be generic, but global functions CAN be generic
  public void registerGlobalFunctions(final Class<?> globalFunctionContainer) {
    if (globalFunctionContainer.getTypeParameters().length > 0)
      throw new IllegalStateException(
          String.format(
              "Global function container class can't be generic, even though Global Functions can: type [%s]",
              globalFunctionContainer));
    flowConfigurationRepo.registerGlobalFunctionContainer(globalFunctionContainer);
  }

  // TODO: Event Profile CAN'T be generic, because it's flow-agnostic and can't have different
  //  generics for different flows to support @InFromFlow, @OutFromFlow, @InOutFromFlow
  //  Therefore, Event functions also CAN'T be generic
  public void registerEventProfile(final Class<?> eventProfileContainer) {
    if (eventProfileContainer.getTypeParameters().length > 0)
      throw new IllegalStateException(
          String.format(
              "Event Profile container can't be generic: type [%s]", eventProfileContainer));
    flowConfigurationRepo.registerEventProfileContainer(eventProfileContainer);
  }

  // TODO: Event Profile CAN'T be generic, because it's flow-agnostic and can't have different
  //  generics for different flows to support @InFromFlow, @OutFromFlow, @InOutFromFlow
  //  Therefore, Event functions also CAN'T be generic
  public void registerEventProfile(final Class<?> eventProfileContainer, boolean isDefault) {
    if (eventProfileContainer.getTypeParameters().length > 0)
      throw new IllegalStateException(
          String.format(
              "Event Profile container can't be generic: type [%s]", eventProfileContainer));
    flowConfigurationRepo.registerEventProfileContainer(eventProfileContainer, isDefault);
  }

  public void initialize() {
    flowConfigurationRepo.initialize();
    flowRunner.initialize();
  }

  @Override
  public <T> FlowExec<T> getFlowExec(Class<T> flowType) {
    return flowRunner.getFlowExec(flowType);
  }

  /**
   * Starts Flows of {@code flowType} at a given point of their execution, e.g. to debug a Flow from a
   * hand-made state. See {@link FlowResume}.
   */
  public <T> FlowResumer<T> getFlowResumer(Class<T> flowType) {
    return flowRunner.getFlowResumer(flowType);
  }

  public void shutdownScheduler() {
    scheduler.shutdownNow();
  }
}
