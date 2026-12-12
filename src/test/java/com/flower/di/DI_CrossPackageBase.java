package com.flower.di;

import com.flower.anno.di.DependencyInjectionState;
import javax.annotation.Nullable;

/** Base of a DI profile in another package (com.flower.di.other.DI_CrossPackageSub), with package-private methods. */
public class DI_CrossPackageBase {
  /** Not overridden by the subclass's package-private helper(), in another package. */
  @DependencyInjectionState
  DI_Client helper() {
    return new DI_Client("base helper");
  }

  /** Unrelated to the subclass's public value(), in another package: its @Nullable doesn't apply to it. */
  @Nullable
  String value() {
    return null;
  }
}
