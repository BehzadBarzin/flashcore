package com.flashcore.notification.service;

import com.flashcore.notification.dto.EmailRequest;
import com.flashcore.notification.exception.EmailDeliveryException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final JavaMailSender mailSender;
    private final TemplateEngine templateEngine;

    @Value("${app.mail.from}")
    private String fromAddress;

    @Value("${app.mail.from-name}")
    private String fromName;

    public void sendEmail(EmailRequest request) {
        try {
            // Step 1: render the HTML template with Thymeleaf.
            // Context carries the model variables (orderId, userName, totalPrice, etc.)
            // The TemplateEngine resolves "order-created" → classpath:/templates/order-created.html,
            // substitutes ${variable} expressions, and returns a final HTML String.
            Context context = new Context(Locale.ENGLISH);
            request.model().forEach(context::setVariable);
            String htmlContent = templateEngine.process(request.templateName(), context);

            // Step 2: build a MIME multipart message.
            // MimeMessageHelper is Spring's convenience wrapper over JavaMail's
            // complex MimeMessage API. setMultipart(false) for simple HTML emails.
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, false, "UTF-8");

            helper.setFrom(fromAddress, fromName);
            helper.setTo(request.to());
            helper.setSubject(request.subject());
            // setText(html, true): second parameter marks content as HTML.
            // Without true, the HTML tags are displayed as plain text.
            helper.setText(htmlContent, true);

            // Step 3: send via SMTP.
            // JavaMailSender.send() is synchronous — it blocks until the SMTP
            // server acknowledges the message. If the SMTP server is down,
            // this throws MailSendException, which the caller catches and
            // converts to EmailDeliveryException for uniform retry handling.
            mailSender.send(mimeMessage);

            log.info("Email sent: to={}, subject={}, template={}",
                    request.to(), request.subject(), request.templateName());

        } catch (Exception ex) {
            throw new EmailDeliveryException(
                    String.format("Failed to send email to %s via template %s: %s",
                            request.to(), request.templateName(), ex.getMessage()),
                    ex
            );
        }
    }
}