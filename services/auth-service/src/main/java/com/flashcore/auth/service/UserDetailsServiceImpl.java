package com.flashcore.auth.service;

import com.flashcore.auth.domain.User;
import com.flashcore.auth.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Spring Security's UserDetailsService contract: given a username (or email),
 * return a UserDetails object. Spring Security calls this during authentication
 * to load the user's credentials and authorities for comparison.
 *
 * We use email as the "username" in Spring Security's terminology because:
 * 1. Emails are globally unique (enforced by DB constraint)
 * 2. Users tend to remember their email better than their chosen username
 * 3. It simplifies password reset flows (email → reset link)
 *
 * The returned UserDetails object is what Spring Security stores in the
 * SecurityContext. It must implement GrantedAuthority for role-based access.
 * We use SimpleGrantedAuthority with "ROLE_" prefix because Spring Security's
 * @PreAuthorize("hasRole('USER')") checks for "ROLE_USER" in the authority list.
 */
@Service
@RequiredArgsConstructor
public class UserDetailsServiceImpl implements UserDetailsService {

    private final UserRepository userRepository;

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException(
                        // Generic message: don't reveal whether email exists in DB.
                        // An attacker probing for valid emails ("email not found" vs "wrong password")
                        // can harvest valid email addresses. The message must be identical for both cases.
                        "Authentication failed"
                ));

        return new org.springframework.security.core.userdetails.User(
                user.getEmail(),
                user.getPasswordHash(),
                user.isEnabled(),
                true,   // accountNonExpired
                true,   // credentialsNonExpired
                true,   // accountNonLocked
                // Spring Security convention: grant authorities are prefixed with "ROLE_"
                // so that hasRole('USER') checks for "ROLE_USER".
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()))
        );
    }
}