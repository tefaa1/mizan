package app.mizan.platform.webhooks;

import java.time.InstantSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import tools.jackson.databind.json.JsonMapper;

/** Webhook and connector wiring. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({WebhookProperties.class, ConnectorSecretProperties.class})
class WebhooksConfiguration {

    @Bean
    ConnectorSecrets connectorSecrets(ConnectorSecretProperties properties) {
        return new ConnectorSecrets(properties);
    }

    @Bean
    WebhookRateLimiter webhookRateLimiter(WebhookProperties properties) {
        return new WebhookRateLimiter(properties.rateLimit().capacity(), properties.rateLimit().period(),
                InstantSource.system());
    }

    /** Before the security chain and the dispatcher: nothing reads a webhook body larger than the limit (fix SEC-3). */
    @Bean
    FilterRegistrationBean<WebhookBodyLimitFilter> webhookBodyLimitFilter(WebhookProperties properties,
            JsonMapper json) {
        FilterRegistrationBean<WebhookBodyLimitFilter> registration = new FilterRegistrationBean<>(
                new WebhookBodyLimitFilter(properties.maxBodySize().toBytes(), json));
        registration.addUrlPatterns("/api/webhooks/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }
}
