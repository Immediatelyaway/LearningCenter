package io.lingua.workspace.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@Configuration
@ConditionalOnProperty(name = "ACCOUNT_SMTP_HOST")
class MailConfig {
    @Bean
    JavaMailSender accountMailSender(@Value("${ACCOUNT_SMTP_HOST}") String host,
                                    @Value("${ACCOUNT_SMTP_PORT:587}") int port,
                                    @Value("${ACCOUNT_SMTP_USERNAME:}") String username,
                                    @Value("${ACCOUNT_SMTP_PASSWORD:}") String password) {
        var sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setUsername(username);
        sender.setPassword(password);
        var settings = sender.getJavaMailProperties();
        settings.setProperty("mail.smtp.auth", Boolean.toString(!username.isBlank()));
        settings.setProperty("mail.smtp.starttls.enable", "true");
        settings.setProperty("mail.smtp.starttls.required", "true");
        settings.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        settings.setProperty("mail.smtp.connectiontimeout", "5000");
        settings.setProperty("mail.smtp.timeout", "5000");
        settings.setProperty("mail.smtp.writetimeout", "5000");
        return sender;
    }
}
