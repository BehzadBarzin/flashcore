package com.flashcore.notification.exception;

// Wraps all mail-related exceptions (MailSendException, MailAuthenticationException)
// into a single checked-free runtime exception. This allows the Kafka consumer's
// retry mechanism to catch it uniformly without unwrapping nested cause chains.
public class EmailDeliveryException extends RuntimeException {

    public EmailDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }
}