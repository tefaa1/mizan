package app.mizan.platform.web;

import app.mizan.platform.security.CurrentUser;
import java.time.InstantSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires {@link Idempotent}: the filter that buffers bodies of requests with an {@code Idempotency-Key}, the interceptor
 * that reserves, replays and stores, and the hourly purge of keys older than {@code app.idempotency.retention}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IdempotencyProperties.class)
class IdempotencyConfiguration implements WebMvcConfigurer {

    /** After the module-flag check ({@code RequiresMode}, order 0): a route that does not exist reserves no key. */
    static final int INTERCEPTOR_ORDER = 100;

    private static final Logger log = LoggerFactory.getLogger(IdempotencyConfiguration.class);

    private final IdempotencyStore store;
    private final IdempotencyInterceptor interceptor;
    private final IdempotencyProperties properties;

    IdempotencyConfiguration(JdbcClient jdbc, PlatformTransactionManager transactionManager, CurrentUser currentUser,
            JsonMapper json, IdempotencyProperties properties) {
        this.store = new IdempotencyStore(jdbc, transactionManager);
        this.interceptor = new IdempotencyInterceptor(store, currentUser, json, properties, InstantSource.system());
        this.properties = properties;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/**").order(INTERCEPTOR_ORDER);
    }

    /** Inside the security filter chain (which binds the tenant), before the dispatcher. */
    @Bean
    FilterRegistrationBean<IdempotencyFilter> idempotencyFilter() {
        FilterRegistrationBean<IdempotencyFilter> registration = new FilterRegistrationBean<>(new IdempotencyFilter());
        registration.addUrlPatterns("/api/*");
        registration.setOrder(Ordered.LOWEST_PRECEDENCE - 100);
        return registration;
    }

    @Scheduled(initialDelayString = "${app.idempotency.purge-initial-delay:10m}",
            fixedDelayString = "${app.idempotency.purge-interval:1h}")
    void purge() {
        try {
            int purged = store.purge(properties.retention());
            if (purged > 0) {
                log.info("Deleted {} idempotency key(s) older than {}", purged, properties.retention());
            }
        } catch (RuntimeException e) {
            log.warn("Idempotency key purge failed; it runs again on schedule", e);
        }
    }

    IdempotencyStore store() {
        return store;
    }
}
