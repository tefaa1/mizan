package app.mizan.platform.audit;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;

@Configuration(proxyBeanMethods = false)
class AuditConfiguration {

    /**
     * Used only when no other {@link ActorProvider} bean exists ({@link Fallback}): everything is attributed to the
     * platform itself.
     */
    @Bean
    @Fallback
    ActorProvider systemActorProvider() {
        return Actor::system;
    }
}
