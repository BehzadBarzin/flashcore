package com.flashcore.notification.service;

import com.flashcore.notification.dto.EmailRequest;
import com.flashcore.notification.exception.EmailDeliveryException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.javamail.JavaMailSender;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import jakarta.mail.internet.MimeMessage;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock private JavaMailSender mailSender;
    @Mock private TemplateEngine templateEngine;
    @Mock private MimeMessage mimeMessage;

    private NotificationService notificationService;

    @BeforeEach
    void setUp() throws Exception {
        notificationService = new NotificationService(mailSender, templateEngine);

        // Inject @Value fields
        var fromField = NotificationService.class.getDeclaredField("fromAddress");
        fromField.setAccessible(true);
        fromField.set(notificationService, "noreply@flashcore.com");

        var fromNameField = NotificationService.class.getDeclaredField("fromName");
        fromNameField.setAccessible(true);
        fromNameField.set(notificationService, "FlashCore");

        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);
        when(templateEngine.process(anyString(), any(Context.class)))
                .thenReturn("<html><body>Test email body</body></html>");
    }

    @Test
    @DisplayName("sendEmail: renders template and sends via JavaMailSender")
    void sendEmail_rendersAndSends() {
        EmailRequest request = new EmailRequest(
                "user@test.com",
                "Test Subject",
                "order-created",
                Map.of("orderId", 42L, "totalPrice", java.math.BigDecimal.valueOf(99.99))
        );

        assertThatNoException().isThrownBy(() -> notificationService.sendEmail(request));

        verify(templateEngine).process(eq("order-created"), any(Context.class));
        verify(mailSender).send(mimeMessage);
    }

    @Test
    @DisplayName("sendEmail: template engine failure → throws EmailDeliveryException")
    void sendEmail_templateFailure_throwsEmailDeliveryException() {
        when(templateEngine.process(anyString(), any(Context.class)))
                .thenThrow(new RuntimeException("Template parse error"));

        EmailRequest request = new EmailRequest(
                "user@test.com", "Test", "broken-template", Map.of());

        assertThatThrownBy(() -> notificationService.sendEmail(request))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("Template parse error");

        // Mail must never be sent if template rendering fails
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("sendEmail: SMTP failure → throws EmailDeliveryException")
    void sendEmail_smtpFailure_throwsEmailDeliveryException() {
        doThrow(new org.springframework.mail.MailSendException("SMTP connection refused"))
                .when(mailSender).send(any(MimeMessage.class));

        EmailRequest request = new EmailRequest(
                "user@test.com", "Test", "order-created",
                Map.of("orderId", 1L, "totalPrice", java.math.BigDecimal.ONE));

        assertThatThrownBy(() -> notificationService.sendEmail(request))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("SMTP connection refused");
    }
}