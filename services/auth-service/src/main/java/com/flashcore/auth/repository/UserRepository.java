package com.flashcore.auth.repository;

import com.flashcore.auth.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    Optional<User> findByUsername(String username);

    boolean existsByEmail(String email);

    boolean existsByUsername(String username);

    /**
     * Updates refresh token fields atomically in a single UPDATE statement.
     *
     * Why @Modifying with a custom JPQL UPDATE instead of:
     *   user.setRefreshTokenHash(hash);
     *   userRepository.save(user);
     *
     * The save() approach performs a SELECT then an UPDATE — two database round trips.
     * The @Modifying JPQL query performs a single UPDATE targeting exactly the
     * columns that changed. For a hot path (refresh token rotation on every access
     * token refresh), this 2× reduction in DB calls matters.
     *
     * @Modifying tells Spring Data that this query modifies data (INSERT/UPDATE/DELETE).
     * Without it, Spring Data treats JPQL as a SELECT and throws an exception.
     * clearAutomatically=true: clears the first-level cache (EntityManager) after the
     * UPDATE so subsequent reads see the new values, not stale cached values.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
        UPDATE User u SET
            u.refreshTokenHash = :tokenHash,
            u.refreshTokenExpiresAt = :expiresAt
        WHERE u.id = :userId
        """)
    int updateRefreshToken(@Param("userId") Long userId,
                           @Param("tokenHash") String tokenHash,
                           @Param("expiresAt") java.time.Instant expiresAt);

    /**
     * Clears the refresh token on logout or explicit revocation.
     * Setting both fields to null invalidates any outstanding refresh token.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
        UPDATE User u SET
            u.refreshTokenHash = null,
            u.refreshTokenExpiresAt = null
        WHERE u.id = :userId
        """)
    int revokeRefreshToken(@Param("userId") Long userId);
}