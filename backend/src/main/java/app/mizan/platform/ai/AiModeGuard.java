package app.mizan.platform.ai;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fails the startup when {@code app.ai.mode} is not {@code off} but no {@link AiStatusProvider} bean is defined
 * (ADR-014): an instance must never claim an AI mode it cannot serve. Runs on the bean definitions, before any bean is
 * created.
 */
@Component
class AiModeGuard implements BeanFactoryPostProcessor, EnvironmentAware {

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        AiMode mode = Binder.get(environment)
                .bind("app.ai.mode", Bindable.of(AiMode.class))
                .orElse(AiMode.OFF);
        if (mode == AiMode.OFF) {
            return;
        }
        if (beanFactory.getBeanNamesForType(AiStatusProvider.class, true, false).length == 0) {
            throw new IllegalStateException("app.ai.mode=" + mode.setting() + ", but no AiStatusProvider bean is "
                    + "defined: this build has no AI gateway, so the AI switch must stay off (ADR-014). Set "
                    + "APP_AI_MODE=off (app.ai.mode=off).");
        }
    }
}
