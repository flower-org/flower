package com.flower.di.other;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.di.DI_RenameMiddle;

/** Overrides DI_RenameBase.value() transitively, through DI_RenameMiddle.value(), and renames it. */
@DependencyInjectionProfile
public class DI_RenameChild extends DI_RenameMiddle {
  @Override
  @DependencyInjectionState(name = "newName")
  public String value() {
    return "child";
  }
}
