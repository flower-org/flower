package com.flower.conf;

/**
 * What the engine does with a preset {@code @State(init = Init.INJECTED)} field: one that is already non-null
 * when the Flow (or EventProfile instance) is created, e.g. set by a constructor, a state factory, or custom
 * state-restoration code before {@link FlowResumer#resume}. Set with {@link
 * FlowerEngine#setPresetInjectedFields}; defaults to {@link #FAIL}.
 */
public enum PresetInjectedFields {
  /** The Flow fails: its future fails, and no Events fire. */
  FAIL,
  /** The preset value is kept, and the DI getter isn't called for that field. */
  PREFER_PRESET,
  /** The preset value is overwritten with the DI getter's value. */
  PREFER_INJECTED
}
