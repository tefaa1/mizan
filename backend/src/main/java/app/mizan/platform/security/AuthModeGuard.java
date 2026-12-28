package app.mizan.platform.security;

import java.util.Arrays;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fails the startup in {@code app.auth.mode=prod} while a {@link PersonaLogin} bean is defined, or when
 * {@code app.auth.personas-enabled=true} (ADR-015). Runs as a bean factory post-processor, so it checks the bean
 * definitions before any bean is created: a misconfigured instance never opens a database pool or a port.
 */
@Component
class AuthModeGuard implements BeanFactoryPostProcessor, EnvironmentAware {

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        // binding validates app.auth (personas-enabled=true with prod throws here at the latest)
        AuthProperties auth = AuthModeConditions.resolve(environment);
        if (auth.mode() != AuthMode.PROD) {
            return;
        }
        String[] personaLogins = beanFactory.getBeanNamesForType(PersonaLogin.class, true, false);
        if (personaLogins.length > 0) {
            throw new IllegalStateException("app.auth.mode=prod, but persona-login bean(s) "
                    + Arrays.toString(personaLogins) + " are defined: persona logins sign anyone in without a password "
                    + "and must not exist outside demo mode (ADR-015). Mark them @ConditionalOnPersonaLogin.");
        }
    }
}
