package com.flashcore.notification.dto;

import java.util.Map;

// An internal DTO used to pass email rendering parameters
// from the consumer layer to the service layer.
public record EmailRequest(
        String to,
        String subject,
        String templateName,       // e.g. "order-created"
        Map<String, Object> model  // variables available in the Thymeleaf template
) {}