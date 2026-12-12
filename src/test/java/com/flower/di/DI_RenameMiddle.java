package com.flower.di;

/** Unannotated public override, in DI_RenameBase's package: makes value() overridable from other packages. */
public class DI_RenameMiddle extends DI_RenameBase {
  @Override
  public String value() {
    return "middle";
  }
}
