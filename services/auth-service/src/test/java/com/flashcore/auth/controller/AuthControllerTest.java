package com.flashcore.auth.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashcore.auth.config.SecurityConfig;
import com.flashcore.auth.dto.*;
import com.flashcore.auth.exception.GlobalExceptionHandler;
import com.flashcore.auth.exception.InvalidTokenException;
import com.flashcore.auth.exception.UserAlreadyExistsException;
import com.flashcore.auth.filter.JwtAuthenticationFilter;
import com.flashcore.auth.service.AuthService;
import com.flashcore.auth.service.JwtService;
import com.flashcore.auth.service.UserDetailsServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * @WebMvcTest: loads ONLY the web layer (controllers, filters, security config).
 * It does NOT load @Service, @Repository, or @Component beans — those are mocked.
 * This makes the test ~10× faster than @SpringBootTest (no JPA, no Kafka, no DB).
 *
 * Why @Import(SecurityConfig.class)?
 * @WebMvcTest includes Spring Security auto-configuration, but it does NOT auto-detect
 * your custom SecurityConfig unless you import it explicitly. Without this import,
 * Spring Security uses its default configuration (HTTP Basic auth), which is completely
 * different from our JWT setup, making tests meaningless.
 *
 * Why @MockBean for JwtService and UserDetailsServiceImpl?
 * SecurityConfig and JwtAuthenticationFilter depend on these.
 * @WebMvcTest cannot instantiate them (no JPA context), so we mock them.
 * MockBean replaces the real bean in the application context for this test slice.
 */
@WebMvcTest(controllers = AuthController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private AuthService authService;

    // Required by SecurityConfig and JwtAuthenticationFilter — must be mocked
    @MockBean
    private JwtService jwtService;

    @MockBean
    private UserDetailsServiceImpl userDetailsService;

    // ── Registration Tests ──────────────────────────────────────────────────

    @Test
    @DisplayName("POST /auth/register — 201 Created with valid request body")
    void register_validRequest_returns201() throws Exception {
        RegisterRequest request = new RegisterRequest(
                "new@example.com", "newuser", "Password1@");
        AuthResponse response = new AuthResponse(
                "access-token", "refresh-token", "Bearer", 900L, 1L, "newuser", "USER");

        when(authService.register(any(RegisterRequest.class))).thenReturn(response);

        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").value("access-token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.userId").value(1))
                .andExpect(jsonPath("$.role").value("USER"))
                // Verify the refresh token IS in the response (needed by client)
                .andExpect(jsonPath("$.refreshToken").value("refresh-token"));
    }

    @Test
    @DisplayName("POST /auth/register — 409 Conflict when email already exists")
    void register_duplicateEmail_returns409() throws Exception {
        RegisterRequest request = new RegisterRequest(
                "taken@example.com", "newuser", "Password1@");

        when(authService.register(any())).thenThrow(
                new UserAlreadyExistsException("Email already registered: taken@example.com"));

        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                // ProblemDetail fields
                .andExpect(jsonPath("$.title").value("User Already Exists"))
                .andExpect(jsonPath("$.detail").value("Email already registered: taken@example.com"))
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    @DisplayName("POST /auth/register — 400 Bad Request with missing email")
    void register_missingEmail_returns400() throws Exception {
        // email is null — @NotBlank + @Email constraints should fire
        String invalidBody = """
            {
              "email": "",
              "username": "newuser",
              "password": "Password1@"
            }
            """;

        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Validation Error"))
                // The errors map should contain the "email" field
                .andExpect(jsonPath("$.errors.email").exists());

        // Service must never be called when validation fails
        verifyNoInteractions(authService);
    }

    @Test
    @DisplayName("POST /auth/register — 400 Bad Request with weak password")
    void register_weakPassword_returns400() throws Exception {
        String bodyWithWeakPassword = """
            {
              "email": "user@example.com",
              "username": "newuser",
              "password": "weakpass"
            }
            """;

        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithWeakPassword))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    // ── Login Tests ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("POST /auth/login — 200 OK with valid credentials")
    void login_validCredentials_returns200() throws Exception {
        LoginRequest request = new LoginRequest("user@example.com", "Password1@");
        AuthResponse response = new AuthResponse(
                "access-token", "refresh-token", "Bearer", 900L, 5L, "user", "USER");

        when(authService.login(any(LoginRequest.class))).thenReturn(response);

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access-token"))
                .andExpect(jsonPath("$.expiresIn").value(900));
    }

    @Test
    @DisplayName("POST /auth/login — 401 Unauthorized with invalid credentials")
    void login_invalidCredentials_returns401() throws Exception {
        LoginRequest request = new LoginRequest("user@example.com", "wrongpassword");

        when(authService.login(any())).thenThrow(
                new InvalidTokenException("Invalid email or password"));

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("Authentication Failed"));
    }

    // ── Refresh Token Tests ─────────────────────────────────────────────────

    @Test
    @DisplayName("POST /auth/refresh — 200 OK with valid refresh token")
    void refresh_validToken_returns200() throws Exception {
        RefreshTokenRequest request = new RefreshTokenRequest("valid-refresh-token");
        AuthResponse response = new AuthResponse(
                "new-access-token", "new-refresh-token", "Bearer", 900L, 5L, "user", "USER");

        when(authService.refresh(any(RefreshTokenRequest.class))).thenReturn(response);

        mockMvc.perform(post("/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("new-access-token"))
                .andExpect(jsonPath("$.refreshToken").value("new-refresh-token"));
    }

    @Test
    @DisplayName("POST /auth/refresh — 401 with already-rotated refresh token")
    void refresh_rotatedToken_returns401() throws Exception {
        RefreshTokenRequest request = new RefreshTokenRequest("stale-token");

        when(authService.refresh(any())).thenThrow(
                new InvalidTokenException("Refresh token has already been used"));

        mockMvc.perform(post("/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    // ── Logout Tests ────────────────────────────────────────────────────────

    @Test
    @DisplayName("POST /auth/logout — 204 No Content for authenticated user")
    @WithMockUser(username = "user@example.com", roles = "USER")
    void logout_authenticatedUser_returns204() throws Exception {
        /*
         * @WithMockUser bypasses the JWT filter and injects a mock Authentication
         * into the SecurityContext directly. This is correct for controller tests:
         * we are not testing the JWT filter here (it has its own test class),
         * we are testing that the controller correctly invokes AuthService.logoutByEmail()
         * when a valid authentication is present.
         */
        doNothing().when(authService).logoutByEmail("user@example.com");

        mockMvc.perform(post("/auth/logout"))
                .andExpect(status().isNoContent());

        verify(authService).logoutByEmail("user@example.com");
    }

    @Test
    @DisplayName("POST /auth/logout — 403 Forbidden for unauthenticated request")
    void logout_unauthenticated_returns403() throws Exception {
        // No @WithMockUser — SecurityContext is empty
        // Spring Security returns 403 (or 401 depending on configuration)
        // before reaching the controller
        mockMvc.perform(post("/auth/logout"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(authService);
    }
}