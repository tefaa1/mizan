package app.mizan.platform.approvals;

import app.mizan.platform.events.EventTopic;
import app.mizan.platform.security.Permissions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares the approvals SSE topic. */
@Configuration(proxyBeanMethods = false)
class ApprovalsConfiguration {

    @Bean
    EventTopic approvalsTopic() {
        return EventTopic.requiring(ApprovalService.TOPIC, Permissions.APPROVALS_READ);
    }
}
