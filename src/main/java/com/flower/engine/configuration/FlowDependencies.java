package com.flower.engine.configuration;

import com.flower.anno.di.DisableDefaultDependencyInjection;
import com.flower.anno.di.Inject;
import com.flower.anno.event.DisableDefaultEventProfiles;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.GlobalFunctionContainer;
import java.lang.annotation.Annotation;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Finds the Flower types (Flows, EventProfiles, Global Function containers) a Flower type refers to:
 * classes in its annotation attributes ({@code @EventProfiles}, {@code @StepCall}, {@code @EventCall},
 * {@code @FlowType(extendz)}, ...) and in its function parameter types ({@code FlowFactoryPrm<ChildFlow>},
 * ...), including those of its superclasses. {@code @DisableDefaultEventProfiles} and {@code
 * @DisableDefaultDependencyInjection} are ignored, as they refer to profiles the Flow doesn't use, and so is {@code
 * @Inject}, which refers to DI profiles, registered as instances.
 */
final class FlowDependencies {
  private FlowDependencies() {}

  static boolean isFlowerType(Class<?> type) {
    return type.isAnnotationPresent(FlowType.class)
        || type.isAnnotationPresent(EventProfileContainer.class)
        || type.isAnnotationPresent(GlobalFunctionContainer.class);
  }

  /** Flower types {@code type} refers to directly; may include {@code type} itself. */
  static Set<Class<?>> referencedBy(Class<?> type) {
    Set<Class<?>> referenced = new LinkedHashSet<>();
    for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
      addFromAnnotations(c.getDeclaredAnnotations(), referenced);
      for (Method method : c.getDeclaredMethods()) {
        addFromAnnotations(method.getDeclaredAnnotations(), referenced);
        for (Annotation[] parameterAnnotations : method.getParameterAnnotations()) {
          addFromAnnotations(parameterAnnotations, referenced);
        }
        for (Type parameterType : method.getGenericParameterTypes()) {
          addFromType(parameterType, referenced);
        }
      }
    }
    return referenced;
  }

  static void addFromAnnotations(Annotation[] annotations, Set<Class<?>> referenced) {
    for (Annotation annotation : annotations) {
      // They list types the Flow doesn't use (disabled defaults), or DI profiles, which are instances registered
      // with the engine, even if a class is also another Flower type
      if (annotation instanceof DisableDefaultEventProfiles
          || annotation instanceof DisableDefaultDependencyInjection
          || annotation instanceof Inject) {
        continue;
      }
      for (Method attribute : annotation.annotationType().getDeclaredMethods()) {
        Object value;
        try {
          value = attribute.invoke(annotation);
        } catch (ReflectiveOperationException | RuntimeException e) {
          // Not accessible, or refers to a class that isn't on the classpath: not a Flower reference
          continue;
        }
        addFromAnnotationValue(value, referenced);
      }
    }
  }

  static void addFromAnnotationValue(Object value, Set<Class<?>> referenced) {
    if (value instanceof Class<?> clazz) {
      addFromType(clazz, referenced);
    } else if (value instanceof Annotation nested) { // e.g. @TransitParametersOverride's parameters
      addFromAnnotations(new Annotation[] {nested}, referenced);
    } else if (value instanceof Object[] values) {
      for (Object element : values) {
        addFromAnnotationValue(element, referenced);
      }
    }
  }

  /** Classes in {@code type}, e.g. {@code FlowFactoryPrm<? extends ChildFlow<String>>}; type variables are skipped. */
  static void addFromType(Type type, Set<Class<?>> referenced) {
    if (type instanceof Class<?> clazz) {
      if (clazz.isArray()) {
        addFromType(clazz.getComponentType(), referenced);
      } else if (isFlowerType(clazz)) {
        referenced.add(clazz);
      }
    } else if (type instanceof ParameterizedType parameterized) {
      addFromType(parameterized.getRawType(), referenced);
      for (Type argument : parameterized.getActualTypeArguments()) {
        addFromType(argument, referenced);
      }
    } else if (type instanceof WildcardType wildcard) {
      for (Type bound : wildcard.getUpperBounds()) {
        addFromType(bound, referenced);
      }
      for (Type bound : wildcard.getLowerBounds()) {
        addFromType(bound, referenced);
      }
    } else if (type instanceof GenericArrayType array) {
      addFromType(array.getGenericComponentType(), referenced);
    }
  }
}
