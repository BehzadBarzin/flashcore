// src/main/java/com/flashcore/auth/exception/UserAlreadyExistsException.java
package com.flashcore.auth.exception;

public class UserAlreadyExistsException extends RuntimeException {
    public UserAlreadyExistsException(String message) {
        super(message);
    }
}