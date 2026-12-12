package com.flower.di.other;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.di.DI_CrossPackageBase;

@DependencyInjectionProfile
public class DI_CrossPackageSub extends DI_CrossPackageBase {
  /** Doesn't override DI_CrossPackageBase.helper(), which is package-private in another package. */
  String helper() {
    return "unrelated";
  }

  /** Doesn't override DI_CrossPackageBase.value(), which is package-private in another package. */
  @DependencyInjectionState
  public String value() {
    return "sub value";
  }
}
