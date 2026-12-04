package com.flower.anno.flow;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE})
public @interface FlowType {
  /**
   * Flow name. If not specified, reflection will be used to get a corresponding full class name.
   *
   * @return Flow name
   */
  String name() default "";

  /**
   * Type of a super-flow that the current flow extends. This Flow inheritance should be accompanied
   * by java class inheritance.
   *
   * @return Super-Flow type
   */
  Class<?> extendz() default void.class;

  /** @return First Step name */
  String firstStep() default "";

  /** True, if Flow can be restarted after reaching its final state, i.e. `FlowExec.continue(finalState)` will restart the Flow.
   * EventProfile states will be reset in this case.
   *
   * For example, a composite Flow that has finished with partial success - in this case we can allow restarting,
   * which could mean retrying only its failed subtasks (stored in its final state).
   * Just as an example, not limited to this scenario.
   */
  boolean restartable() default false;

  /**
   * When {@code true}, {@code Flower.initialize()} verifies that this Flow is a DAG: reachable Step
   * transitions contain no cycles, every reachable child Flow invoked via {@code @FlowFactory}
   * (including registered sub-flows) is provably acyclic, and the Flow call graph contains no
   * cycles. Inherited by sub-flows ({@link #extendz()}).
   *
   * @return whether this Flow must be acyclic
   */
  boolean acyclic() default false;

  /**
   * Optional: what the Flow does, shown as the title of the generated Mermaid diagram.
   *
   * @return Flow note
   */
  String note() default "";
}
