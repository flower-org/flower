package com.flower.engine.runner.event;

import com.flower.conf.FlowInfoPrm;
import com.flower.conf.StepInfoPrm;
import java.util.Map;

import javax.annotation.Nullable;

public interface EventParametersProvider {
  FlowInfoPrm getFlowInfo();

  /** The Flow's state object, for @FlowState. */
  Object getFlowState();

  /** All EventProfile states of the Flow by EventProfile class, for @EventProfileStates. */
  Map<Class<?>, Object> getEventProfileStates();

  StepInfoPrm getStepInfo();

  void setStepInfo(@Nullable StepInfoPrm stepInfoPrm);
}
