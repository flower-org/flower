package com.flower.engine.runner.step;

import com.flower.conf.Transition;

import javax.annotation.Nullable;

public interface InternalTransition extends Transition {
  @Nullable
  String getNote();

  /** @return name of the Transition parameter this Transition was injected as, if known */
  @Nullable
  String getParameterName();
}
