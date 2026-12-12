package com.flower.anno.flow;

/** How a State field is initialized when its Flow or EventProfile instance is created, see {@link State#init()}. */
public enum Init {
  /** No guarantee: the field may be null until a function sets it. */
  NONE,
  /**
   * Set by a field initializer ({@code @State(init = Init.INITIALIZED) Integer x = 0;}) or by every constructor.
   * Verified non-null when the Flow starts (or the EventProfile instance is created): if it's null, the Flow
   * fails.
   */
  INITIALIZED,
  /**
   * Set by Dependency Injection when the Flow (or EventProfile instance) is created, from a DI profile attached
   * with {@code @Inject} or registered as a default. Read-only for functions: usable as {@code @In} / {@code
   * @InFromFlow}, not as {@code @Out} / {@code @InOut} / {@code returnTo}. See docs/dependency-injection.md.
   */
  INJECTED
}
