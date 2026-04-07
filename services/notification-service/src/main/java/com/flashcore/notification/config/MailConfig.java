package com.flashcore.notification.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

/**
 * Explicit JavaMailSender configuration.
 *
 * ── Why not rely solely on Spring Boot's mail auto-configuration? ────────────
 * spring-boot-starter-mail auto-configures a JavaMailSenderImpl bean from the
 * spring.mail.* properties in application.yaml. For simple cases this is enough,
 * but it has two gaps this class fills:
 *
 * 1. PROFILE ISOLATION — The auto-configured bean always points to the SMTP host
 *    defined in properties (Mailhog in Docker, a real SMTP relay in production).
 *    By defining a @Profile("dev") override here we can route test emails to
 *    Mailhog (localhost:1025) during local development WITHOUT Vault or Docker,
 *    falling through to the auto-configured bean in all other profiles.
 *    This prevents developers accidentally sending real emails during local runs.
 *
 * 2. EXPLICIT TIMEOUT DOCUMENTATION — Spring Boot reads mail.smtp.timeout etc.
 *    from spring.mail.properties, but those keys are opaque strings buried in
 *    YAML. Defining them here as named @Value fields makes the intent visible
 *    to the reader and keeps timeout reasoning in one place alongside comments
 *    explaining what breaks if each value is wrong.
 *
 * ── How JavaMailSenderImpl works internally ──────────────────────────────────
 * JavaMailSenderImpl wraps the Jakarta Mail (formerly JavaMail) API.
 * When send() is called:
 *   1. It opens a TCP connection to the SMTP host:port
 *   2. Performs the SMTP handshake (EHLO, STARTTLS if enabled, AUTH LOGIN)
 *   3. Issues MAIL FROM, RCPT TO, DATA commands
 *   4. The SMTP server queues the message and responds "250 OK"
 *   5. The TCP connection is closed (or kept alive if connection pooling is on)
 *
 * The entire send() is SYNCHRONOUS and BLOCKING. NotificationService calls it
 * from a @KafkaListener method, which runs on a Kafka consumer thread.
 * If send() hangs (SMTP server unresponsive), the Kafka consumer thread is
 * blocked — it cannot process the next message until send() returns or times out.
 * This is why the SMTP timeouts below are critical: without them, a single
 * unresponsive SMTP server can freeze ALL Kafka consumer threads permanently.
 *
 * ── Why not use async email sending? ─────────────────────────────────────────
 * OrderEventConsumer already runs on a Kafka consumer thread pool (concurrency=3).
 * Adding another async layer (CompletableFuture, @Async) would complicate the
 * Kafka acknowledgment flow: we must NOT call ack.acknowledge() until the email
 * is confirmed sent, otherwise a restart could miss the email entirely.
 * The synchronous model (send → mark → ack) is simpler and correct.
 * The SMTP timeouts (5s connect, 10s read) cap the worst-case blocking time.
 *
 * ── Mailhog (development mail server) ────────────────────────────────────────
 * Mailhog is a fake SMTP server that accepts all emails and displays them in a
 * web UI (http://localhost:8025). It is declared in docker-compose.yml and is
 * the SMTP target during local development.
 * It does NOT relay emails externally — no real user can receive them.
 * This means developers can run the full notification flow (Kafka → email) without
 * polluting real inboxes or requiring credentials for a real mail provider.
 */
@Configuration
public class MailConfig {

    @Value("${spring.mail.host}")
    private String host;

    @Value("${spring.mail.port}")
    private int port;

    @Value("${spring.mail.username:}")
    private String username;

    @Value("${spring.mail.password:}")
    private String password;

    // Timeouts in milliseconds. All three exist because SMTP failures manifest
    // in different phases of the TCP/SMTP exchange:
    //
    // connectionTimeout: time to establish the TCP connection.
    //   If the SMTP host is unreachable (wrong IP, firewall), this is where
    //   it hangs. 5 seconds is aggressive but acceptable — if we can't connect
    //   in 5s, the server is not reachable and retrying immediately won't help.
    //
    // timeout (read timeout): time to wait for a response to a command
    //   (EHLO, MAIL FROM, DATA, etc.) after the connection is established.
    //   If the SMTP server accepts the connection but then goes silent mid-transfer,
    //   this catches it. 10 seconds is generous for SMTP command round-trips.
    //
    // writeTimeout: time to write data (the email body) to the socket.
    //   For large HTML emails with attachments, a slow connection could stall here.
    //   10 seconds is sufficient for our plain HTML notification emails.
    @Value("${spring.mail.properties.mail.smtp.connectiontimeout:5000}")
    private int connectionTimeout;

    @Value("${spring.mail.properties.mail.smtp.timeout:10000}")
    private int readTimeout;

    @Value("${spring.mail.properties.mail.smtp.writetimeout:10000}")
    private int writeTimeout;

    /**
     * Production / staging / test mail sender.
     *
     * Active for all profiles EXCEPT "dev". In Docker Compose this points to
     * Mailhog (SMTP_HOST=mailhog, SMTP_PORT=1025). In a real production
     * environment, SMTP_HOST/PORT/username/password come from Vault.
     *
     * Why @Profile("!dev") instead of a default bean?
     * We want the dev profile to override with a zero-config Mailhog sender
     * (no auth, no TLS) without having to also disable auto-configuration.
     * Two profile-scoped beans are cleaner than conditional properties.
     */
    @Bean
    @Profile("!dev")
    public JavaMailSender javaMailSender() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);

        // Only set credentials if provided — Mailhog in Docker does not require auth.
        // An empty username with AUTH enabled causes SMTP 535 Authentication Failure.
        if (username != null && !username.isBlank()) {
            sender.setUsername(username);
            sender.setPassword(password);
        }

        Properties props = sender.getJavaMailProperties();

        // smtp.auth: required for all real SMTP relays (SendGrid, SES, Mailgun).
        // Set to false only when username is blank (Mailhog without auth).
        props.put("mail.smtp.auth", username != null && !username.isBlank());

        // STARTTLS upgrades an existing plain TCP connection to TLS.
        // The alternative (mail.smtp.ssl.enable) opens an SSL connection from
        // the start (port 465). STARTTLS on port 587 is the modern standard.
        // Without TLS, credentials and email content are sent in plain text —
        // unacceptable for any network outside localhost.
        props.put("mail.smtp.starttls.enable", true);

        // Require the STARTTLS upgrade to succeed. Without this, JavaMail silently
        // falls back to plain text if the server does not support STARTTLS —
        // a configuration error becomes a security hole.
        props.put("mail.smtp.starttls.required", true);

        props.put("mail.smtp.connectiontimeout", connectionTimeout);
        props.put("mail.smtp.timeout", readTimeout);
        props.put("mail.smtp.writetimeout", writeTimeout);

        // Transport protocol: smtp (plain or STARTTLS) vs smtps (SSL from start).
        // We use smtp + STARTTLS (port 587), not smtps (port 465).
        props.put("mail.transport.protocol", "smtp");

        return sender;
    }

    /**
     * Development mail sender: points to local Mailhog, no auth, no TLS.
     *
     * Mailhog listens on port 1025 (SMTP) and 8025 (web UI).
     * It accepts all emails without authentication and without TLS —
     * adding TLS or auth config would cause connection failures to Mailhog.
     *
     * Why hardcode localhost:1025 instead of reading from properties?
     * The dev profile is ONLY used by developers running Docker Compose locally.
     * Mailhog is always at localhost:1025 in that context (docker-compose.yml
     * maps container port 1025 to host port 1025). Hardcoding removes any
     * risk of the dev sender accidentally being redirected to a real SMTP relay
     * by a misconfigured SMTP_HOST environment variable.
     *
     * @Profile("dev"): activated by -Dspring.profiles.active=dev or
     * SPRING_PROFILES_ACTIVE=dev. The @Profile("!dev") bean above is skipped
     * when this profile is active, so only one JavaMailSender bean exists.
     */
    @Bean
    @Profile("dev")
    public JavaMailSender devJavaMailSender() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost("localhost");
        sender.setPort(1025);
        // No username, no password, no TLS — Mailhog does not require any of these.
        // Setting them would cause "535 Authentication required" from Mailhog.

        Properties props = sender.getJavaMailProperties();
        props.put("mail.smtp.auth", false);
        props.put("mail.smtp.starttls.enable", false);
        props.put("mail.transport.protocol", "smtp");

        return sender;
    }
}

