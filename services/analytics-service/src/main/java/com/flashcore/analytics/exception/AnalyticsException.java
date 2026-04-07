// exception/AnalyticsException.java
package com.flashcore.analytics.exception;

public class AnalyticsException extends RuntimeException {
    public AnalyticsException(String message) {
        super(message);
    }
    public AnalyticsException(String message, Throwable cause) {
        super(message, cause);
    }
}