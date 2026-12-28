package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import java.time.Duration;
import java.time.InstantSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Demo wiring. The settings ({@code app.demo.*}) bind in every auth mode; the sandbox machinery (rate limiter, the pool
 * worker's {@code mizan_cloner} connections) exists only in demo mode (ADR-015).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DemoProperties.class)
class DemoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnDemoMode
    static class SandboxConfiguration {

        @Bean
        SandboxRateLimiter sandboxRateLimiter(DemoProperties properties) {
            return new SandboxRateLimiter(properties.sandbox().maxNewPerClientPerHour(), Duration.ofHours(1),
                    InstantSource.system());
        }

        /** The pool worker's connection as {@code mizan_cloner}; its URL defaults to the API's. */
        @Bean
        SandboxCloner sandboxCloner(DemoProperties properties, Environment environment) {
            return new SandboxCloner(properties.cloner(), environment.getProperty("spring.datasource.url"));
        }
    }
}
