package wprebuild.app.cluster;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executor;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Wires cluster beans when {@code wp.cluster.enabled=true}. Properties bind even when disabled. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClusterProperties.class)
class ClusterConfig {

    @Bean
    DrainState drainState() {
        return new DrainState();
    }

    @Bean(name = "cluster")
    ClusterHealthIndicator clusterHealthIndicator(
            ClusterProperties properties,
            DrainState drainState,
            ObjectProvider<LeaseKeeper> leaseKeeper,
            ObjectProvider<ClusterListener> listener,
            ApplicationEventPublisher events) {
        return new ClusterHealthIndicator(
                properties, drainState, leaseKeeper::getIfAvailable, listener::getIfAvailable, events);
    }

    @Bean
    DataDirectoryLock dataDirectoryLock(@Value("${wp.data-dir:data}") Path dataDir) {
        return new DataDirectoryLock(dataDir);
    }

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
            JdbcProjectLeases leases, ClusterProperties properties, ClusterMeters meters, DrainState drainState) {
        return new ClusterProjectOwnership(leases, properties.localValidity(), System::nanoTime, meters, drainState);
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
            ClusterMeters meters,
            DrainState drainState,
            @Value("${spring.lifecycle.timeout-per-shutdown-phase:30s}") Duration shutdownTimeout) {
        return new LeaseKeeper(
                ownership, leases, properties, events, clusterLostExecutor, meters, drainState, shutdownTimeout);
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

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    ClusterDirectory clusterDirectory(
            DataSource dataSource, ClusterInstanceId instanceId, ClusterProperties properties) {
        return new ClusterDirectory(dataSource, instanceId.value(), properties.leaseTtl());
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    OwnerForwarder ownerForwarder(ClusterProperties properties, ClusterInstanceId instanceId, ClusterMeters meters) {
        return new OwnerForwarder(properties, instanceId.value(), meters);
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    FilterRegistrationBean<ProjectRoutingFilter> projectRoutingFilter(
            ClusterDirectory directory, ProjectOwnership ownership, OwnerForwarder forwarder) {
        FilterRegistrationBean<ProjectRoutingFilter> registration =
                new FilterRegistrationBean<>(new ProjectRoutingFilter(directory, ownership, forwarder));
        registration.setOrder(ClusterFilterOrder.ROUTING);
        registration.setName("projectRoutingFilter");
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    FilterRegistrationBean<McpRoutingFilter> mcpRoutingFilter(
            ClusterDirectory directory,
            ProjectOwnership ownership,
            OwnerForwarder forwarder,
            ClusterMeters meters,
            JsonMapper json,
            @Value("${wp.mcp.max-request-bytes:262144}") int maxRequestBytes) {
        FilterRegistrationBean<McpRoutingFilter> registration = new FilterRegistrationBean<>(
                new McpRoutingFilter(directory, ownership, forwarder, meters, json, maxRequestBytes));
        registration.setOrder(ClusterFilterOrder.MCP_ROUTING);
        registration.setName("mcpRoutingFilter");
        registration.addUrlPatterns("/mcp", "/mcp/*");
        return registration;
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "false", matchIfMissing = true)
    ClusterBroadcast noOpClusterBroadcast() {
        return new NoOpClusterBroadcast();
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    ClusterBroadcast clusterBroadcast(
            DataSource dataSource, ClusterInstanceId instanceId, ClusterMeters meters, JsonMapper json) {
        return new JdbcClusterBroadcast(dataSource, instanceId.value(), meters, json);
    }

    @Bean
    @ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
    ClusterListener clusterListener(
            @Value("${spring.datasource.url}") String jdbcUrl,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password:}") String password,
            ClusterInstanceId instanceId,
            ApplicationEventPublisher events,
            ClusterMeters meters) {
        return new ClusterListener(jdbcUrl, username, password, instanceId.value(), events, meters);
    }
}
