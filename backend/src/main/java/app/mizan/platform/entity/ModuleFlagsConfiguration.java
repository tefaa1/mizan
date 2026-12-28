package app.mizan.platform.entity;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the module-flag check ({@link RequiresMode}) for every API route, before any other interceptor. */
@Configuration(proxyBeanMethods = false)
class ModuleFlagsConfiguration implements WebMvcConfigurer {

    private final EntityContext entityContext;

    ModuleFlagsConfiguration(EntityContext entityContext) {
        this.entityContext = entityContext;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RequiresModeInterceptor(entityContext)).addPathPatterns("/api/**").order(0);
    }
}
