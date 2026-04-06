package com.flashcore.auth.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/**
 * The User entity is the only domain object in auth-service.
 * It is deliberately minimal: auth-service does not store profile information
 * (name, address, preferences) — those belong in a profile service.
 * Auth-service stores ONLY what is needed to authenticate and authorize.
 *
 * Why store refreshToken here instead of a separate table?
 * For simplicity in this tutorial. At production scale, you would create a
 * refresh_tokens table with (id, userId, tokenHash, issuedAt, expiresAt, revokedAt).
 * This enables:
 *   1. Multiple sessions per user (multiple refresh tokens)
 *   2. Explicit revocation of individual sessions
 *   3. Audit trail of all sessions
 * The single-field approach only supports one active session per user.
 */
@Entity
@Table(name = "users",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_users_email", columnNames = "email"),
                @UniqueConstraint(name = "uk_users_username", columnNames = "username")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 100)
    private String email;

    @Column(nullable = false, unique = true, length = 50)
    private String username;

    /**
     * Always stores a BCrypt hash, never the plaintext password.
     * BCrypt output is always 60 characters regardless of input length,
     * so the column length is exactly 60.
     *
     * The @Column name is "password_hash" (not "password") to make it
     * impossible to accidentally return the password field in a SELECT *.
     * Even if you accidentally expose User objects via an endpoint, "password_hash"
     * makes it visually obvious this is not something to include in API responses.
     */
    @Column(name = "password_hash", nullable = false, length = 60)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Role role = Role.USER;

    /**
     * Stores the hashed refresh token.
     * We hash it before storage because a refresh token is equivalent to a password:
     * if the refresh_token column is leaked (SQL injection, backup exposure),
     * the attacker cannot use the hash to obtain new access tokens.
     * During refresh, we hash the incoming token and compare to this stored hash.
     */
    @Column(name = "refresh_token_hash", length = 255)
    private String refreshTokenHash;

    @Column(name = "refresh_token_expires_at")
    private Instant refreshTokenExpiresAt;

    @Column(nullable = false)
    @Builder.Default
    private boolean enabled = true;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public enum Role {
        USER, ADMIN, MODERATOR
    }
}