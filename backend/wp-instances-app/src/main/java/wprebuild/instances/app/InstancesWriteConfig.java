package wprebuild.instances.app;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import wprebuild.instances.InstanceStore;
import wprebuild.instances.TraceQueries;
import wprebuild.instances.rules.CachedRuleSource;

/** Wires kernel JDBC types for write and read APIs (P6-59 / P6-60). */
@Configuration
class InstancesWriteConfig {

    @Bean
    InstanceStore instanceStore(@Qualifier(InstancesDataSourceConfig.INSTANCES_DATA_SOURCE) DataSource dataSource) {
        return new InstanceStore(dataSource);
    }

    @Bean
    TraceQueries traceQueries(@Qualifier(InstancesDataSourceConfig.INSTANCES_DATA_SOURCE) DataSource dataSource) {
        return new TraceQueries(dataSource);
    }

    @Bean
    CachedRuleSource cachedRuleSource(
            @Qualifier(InstancesDataSourceConfig.PROJECTION_DATA_SOURCE) DataSource projectionDataSource) {
        return new CachedRuleSource(projectionDataSource);
    }
}
