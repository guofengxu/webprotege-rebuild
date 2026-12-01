package wprebuild.app.integration;

import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** Binds {@code wp.webhooks.*}, {@code wp.kafka.*} and {@code wp.mail.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({WebhookProperties.class, KafkaPublisherProperties.class, MailProperties.class})
class IntegrationConfig {

    @Bean
    @Conditional(MailSmtpConfiguredCondition.class)
    JavaMailSender javaMailSender(MailProperties properties) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(properties.host());
        sender.setPort(properties.port());
        sender.setProtocol("smtp");
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        if (properties.username() != null) {
            sender.setUsername(properties.username());
            sender.setPassword(properties.password() == null ? "" : properties.password());
        }
        Properties javaMail = sender.getJavaMailProperties();
        javaMail.put("mail.smtp.auth", Boolean.toString(properties.username() != null));
        javaMail.put("mail.smtp.starttls.enable", Boolean.toString(properties.starttls()));
        javaMail.put("mail.smtp.starttls.required", Boolean.toString(properties.starttls()));
        return sender;
    }

    /** {@code enabled=true} and a non-blank host; otherwise no send bean and no dispatcher. */
    static final class MailSmtpConfiguredCondition extends SpringBootCondition {
        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            boolean enabled = Boolean.parseBoolean(context.getEnvironment().getProperty("wp.mail.enabled", "false"));
            String host = context.getEnvironment().getProperty("wp.mail.host");
            if (enabled && host != null && !host.isBlank()) {
                return ConditionOutcome.match("wp.mail SMTP is configured");
            }
            return ConditionOutcome.noMatch("wp.mail disabled or host empty");
        }
    }
}
