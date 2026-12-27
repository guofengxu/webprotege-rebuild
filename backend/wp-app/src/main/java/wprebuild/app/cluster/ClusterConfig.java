package wprebuild.app.cluster;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.Executor;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Wires cluster beans when {@code wp.cluster.enabled=true}. Properties bind even when disabled. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClusterProperties.class)
class ClusterConfig {

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    ClusterInstanceId clusterInstanceId() {
        return ClusterInstanceId.generate();
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    JdbcProjectLeases jdbcProjectLeases(
            DataSource dataSource, ClusterInstanceId instanceId, ClusterProperties properties) {
        return new JdbcProjectLeases(dataSource, instanceId.value(), properties.leaseTtl());
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    ClusterMeters clusterMeters(ObjectProvider<MeterRegistry> meters) {
        return new ClusterMeters(meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    ClusterProjectOwnership clusterProjectOwnership(
            JdbcProjectLeases leases, ClusterProperties properties, ClusterMeters meters) {
        return new ClusterProjectOwnership(leases, properties.localValidity(), System::nanoTime, meters);
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    Executor clusterLostExecutor() {
        return command -> Thread.ofVirtual().name("wp-cluster-lost-", 0).start(command);
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    LeaseKeeper leaseKeeper(
            ClusterProjectOwnership ownership,
            JdbcProjectLeases leases,
            ClusterProperties properties,
            ApplicationEventPublisher events,
            Executor clusterLostExecutor,
            ClusterMeters meters) {
        return new LeaseKeeper(ownership, leases, properties, events, clusterLostExecutor, meters);
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    LeaseAppendFence leaseAppendFence(
            JdbcClient jdbc,
            ClusterProjectOwnership ownership,
            ClusterInstanceId instanceId,
            ApplicationEventPublisher events,
            Executor clusterLostExecutor,
            ClusterMeters meters) {
        return new LeaseAppendFence(jdbc, ownership, instanceId.value(), events, clusterLostExecutor, meters);
    }
}
