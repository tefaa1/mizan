package app.mizan.platform.jobs;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(JobProperties.class)
class JobsConfiguration {

    @Bean
    JobStore jobStore(JdbcClient jdbc, JsonMapper json) {
        return new JobStore(jdbc, json);
    }

    @Bean
    JobRunner jobRunner(JobStore store, PlatformTransactionManager transactionManager,
            ObjectProvider<JobHandler> handlers, JobProperties properties, JsonMapper json) {
        return new JobRunner(store, new TransactionTemplate(transactionManager),
                () -> handlers.orderedStream().toList(), properties, json, workerId());
    }

    @Bean
    JobQueue jobQueue(JobStore store, JsonMapper json, JobRunner runner) {
        return new JdbcJobQueue(store, json, runner::wakeUp);
    }

    /** host:pid:random, so restarts and several processes on one host are told apart in {@code work_item.locked_by}. */
    private static String workerId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            host = "worker";
        }
        return host + ":" + ProcessHandle.current().pid() + ":"
                + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
    }
}
