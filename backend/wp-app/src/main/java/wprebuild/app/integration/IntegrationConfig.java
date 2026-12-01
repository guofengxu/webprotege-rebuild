package wprebuild.app.integration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds {@code wp.webhooks.*}, {@code wp.kafka.*} and {@code wp.mail.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({WebhookProperties.class, KafkaPublisherProperties.class, MailProperties.class})
class IntegrationConfig {}
