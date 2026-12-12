package com.flower.di;

import com.flower.anno.di.DependencyInjectionState;

/** Package-private annotated getter, renamed in another package through DI_RenameMiddle's public override. */
public class DI_RenameBase {
  @DependencyInjectionState(name = "oldName")
  String value() {
    return "base";
  }
}
