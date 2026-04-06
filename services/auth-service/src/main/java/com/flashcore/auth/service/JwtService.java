package com.flashcore.auth.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Handles all JWT operations: generation, validation, claims extraction.
 *
 * JJWT 0.12.x API differences from 0.11.x:
 * - Jwts.builder() and Jwts.parser() are unchanged
 * - Keys.hmacShaKeyFor() replaces the deprecated string-based Keys.secretKeyFor()
 * - .verifyWith(key) replaces .setSigningKey(key) on the parser
 * - .parseSignedClaims() replaces .parseClaimsJws() and returns Jws<Claims>
 * - Claim setters use fluent .claim(key, value) or .subject(), .expiration()
 *   rather than the old setClaims(), setSubject(), setExpiration()
 *
 * Why a single JwtService for both access and refresh tokens?
 * Both tokens use the same JWT structure but different signing keys and
 * different expiration times. A single service with configurable parameters
 * prevents code duplication. The different keys ensure a refresh token
 * cannot be used as an access token (they are signed with different secrets,
 * so the access token validator will reject a refresh token).
 */
@Slf4j
@Service
public class JwtService {

    private final SecretKey accessTokenKey;
    private final SecretKey refreshTokenKey;
    private final long accessTokenExpirationMs;
    private final long refreshTokenExpirationMs;

    public JwtService(
            @Value("${flashcore.jwt.secret}") String jwtSecret,
            @Value("${flashcore.jwt.refresh-secret}") String refreshSecret,
            @Value("${flashcore.jwt.access-token-expiration-ms}") long accessTokenExpirationMs,
            @Value("${flashcore.jwt.refresh-token-expiration-ms}") long refreshTokenExpirationMs) {

        // Keys.hmacShaKeyFor() derives a SecretKey from raw bytes.
        // The key MUST be at least 256 bits (32 bytes) for HS256.
        // A shorter key causes a WeakKeyException at construction time — fail fast.
        // We use UTF-8 bytes from the Vault-injected string.
        // In production, generate a random 512-bit key with:
        //   openssl rand -base64 64
        this.accessTokenKey = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        this.refreshTokenKey = Keys.hmacShaKeyFor(refreshSecret.getBytes(StandardCharsets.UTF_8));
        this.accessTokenExpirationMs = accessTokenExpirationMs;
        this.refreshTokenExpirationMs = refreshTokenExpirationMs;
    }

    /**
     * Generates an access token for the authenticated user.
     *
     * Claims included:
     *   sub (subject): the username — standard JWT claim
     *   userId: the database primary key — used by downstream services via X-User-Id header
     *   role: the user's role — used for @PreAuthorize in downstream services
     *   type: "ACCESS" — prevents using a refresh token as an access token even if
     *          the same key were accidentally used for both (defence in depth)
     *
     * Why not put more information in the JWT (email, full name, etc.)?
     * Every byte in the JWT is transmitted in every request header.
     * A large JWT causes HTTP header size limit issues (many reverse proxies
     * reject requests with headers > 8KB).
     * Put only what downstream services NEED to make authorization decisions.
     */
    public String generateAccessToken(UserDetails userDetails, Long userId, String role) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", userId);
        claims.put("role", role);
        claims.put("type", "ACCESS");
        return buildToken(claims, userDetails.getUsername(),
                accessTokenExpirationMs, accessTokenKey);
    }

    public String generateRefreshToken(UserDetails userDetails) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("type", "REFRESH");
        return buildToken(claims, userDetails.getUsername(),
                refreshTokenExpirationMs, refreshTokenKey);
    }

    private String buildToken(Map<String, Object> extraClaims, String subject,
                              long expirationMs, SecretKey signingKey) {
        Instant now = Instant.now();
        return Jwts.builder()
                .claims(extraClaims)
                .subject(subject)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusMillis(expirationMs)))
                // signWith() with explicit algorithm prevents algorithm confusion attacks.
                // Without explicit algorithm, an attacker could craft a token with alg=none.
                // JJWT 0.12 rejects alg=none by default, but being explicit is safer.
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject, accessTokenKey);
    }

    public Long extractUserId(String token) {
        Claims claims = extractAllClaims(token, accessTokenKey);
        return ((Number) claims.get("userId")).longValue();
    }

    public String extractRole(String token) {
        return extractClaim(token, claims -> (String) claims.get("role"), accessTokenKey);
    }

    /**
     * Validates the access token against the user's current state.
     *
     * Two-layer validation:
     * 1. Signature + expiry (cryptographic): done by extractAllClaims() —
     *    any tampered or expired token throws JwtException before we get here
     * 2. Username match (logical): ensures the token was issued for THIS user,
     *    not another user whose token happens to be valid
     *
     * What we do NOT check: token revocation.
     * JWT stateless validation cannot detect revoked tokens without a database lookup
     * (which defeats the purpose of stateless auth). For production, consider:
     * - Short access token TTL (15 min) + token revocation list in Redis
     * - Or: use opaque tokens (random string) for the access token, validated
     *   via a fast Redis lookup — more revocable but requires network call
     */
    public boolean isAccessTokenValid(String token, UserDetails userDetails) {
        try {
            final String username = extractUsername(token);
            return username.equals(userDetails.getUsername())
                    && !isTokenExpired(token, accessTokenKey)
                    && "ACCESS".equals(extractClaim(token,
                    c -> (String) c.get("type"), accessTokenKey));
        } catch (JwtException e) {
            log.warn("JWT validation failed: {}", e.getMessage());
            return false;
        }
    }

    public boolean isRefreshTokenValid(String token) {
        try {
            return !isTokenExpired(token, refreshTokenKey)
                    && "REFRESH".equals(extractClaim(token,
                    c -> (String) c.get("type"), refreshTokenKey));
        } catch (JwtException e) {
            log.warn("Refresh token validation failed: {}", e.getMessage());
            return false;
        }
    }

    public String extractUsernameFromRefreshToken(String token) {
        return extractClaim(token, Claims::getSubject, refreshTokenKey);
    }

    private boolean isTokenExpired(String token, SecretKey key) {
        return extractClaim(token, Claims::getExpiration, key).before(new Date());
    }

    private <T> T extractClaim(String token, Function<Claims, T> claimsResolver,
                               SecretKey key) {
        return claimsResolver.apply(extractAllClaims(token, key));
    }

    /**
     * Core parsing method. Any issue with the token (expired, invalid signature,
     * malformed structure) results in a JwtException subclass being thrown here.
     *
     * ExpiredJwtException: token is structurally valid but past its expiration time.
     * MalformedJwtException: token string is not valid Base64url.{Base64url}.{Base64url}
     * SignatureException: signature verification failed (tampered payload or wrong key)
     * UnsupportedJwtException: e.g., alg=none submitted (JJWT 0.12 rejects this)
     */
    private Claims extractAllClaims(String token, SecretKey key) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}