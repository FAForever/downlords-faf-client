package com.faforever.client.mapstruct;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.DependencyDescriptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ContextAnnotationAutowireCandidateResolver;

import java.lang.reflect.Field;

/**
 * Injects mappers into other mappers lazily.
 * <p>
 * The mappers use each other in cycles (for example map, review and replay mappers), and MapStruct injects them through
 * fields. Spring can only resolve such cycles by injecting a partially created bean, which Spring AOT cannot do because
 * its generated code injects the fields while creating the bean. A lazy reference breaks the cycle in either mode.
 * MapStruct offers no way to annotate the generated fields with {@code @Lazy}, so it is decided here instead.
 */
@Configuration
public class MapperInjectionConfig {

  private static final String MAPPER_PACKAGE = MapperInjectionConfig.class.getPackageName();

  @Bean
  static BeanFactoryPostProcessor lazyMapperInjectionPostProcessor() {
    return beanFactory -> ((DefaultListableBeanFactory) beanFactory).setAutowireCandidateResolver(
        new LazyMapperInjectionResolver());
  }

  static class LazyMapperInjectionResolver extends ContextAnnotationAutowireCandidateResolver {

    @Override
    protected boolean isLazy(DependencyDescriptor descriptor) {
      return super.isLazy(descriptor) || isMapperInjectedIntoMapper(descriptor);
    }

    private static boolean isMapperInjectedIntoMapper(DependencyDescriptor descriptor) {
      Field field = descriptor.getField();
      Class<?> dependencyType = descriptor.getDependencyType();
      return field != null && dependencyType.isInterface() && MAPPER_PACKAGE.equals(
          dependencyType.getPackageName()) && MAPPER_PACKAGE.equals(field.getDeclaringClass().getPackageName());
    }
  }
}
