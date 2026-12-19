package com.paymentplatform.individuals.unit;

import com.paymentplatform.individuals.api.model.CurrentUserResponse;
import com.paymentplatform.individuals.api.model.LoginRequest;
import com.paymentplatform.individuals.api.model.RefreshTokenRequest;
import com.paymentplatform.individuals.api.model.RegistrationRequest;
import com.paymentplatform.individuals.api.model.TokenResponse;
import com.paymentplatform.individuals.error.EmailAlreadyExistsException;
import com.paymentplatform.individuals.error.ErrorCode;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.ExternalServiceUnavailableException;
import com.paymentplatform.individuals.error.InconsistentRegistrationException;
import com.paymentplatform.individuals.error.InvalidAccessTokenException;
import com.paymentplatform.individuals.error.InvalidCredentialsException;
import com.paymentplatform.individuals.error.InvalidRefreshTokenException;
import com.paymentplatform.individuals.error.KeycloakUnavailableException;
import com.paymentplatform.individuals.error.PasswordMismatchException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.gateway.PersonGateway;
import com.paymentplatform.individuals.keycloak.AuthTokens;
import com.paymentplatform.individuals.keycloak.KeycloakGateway;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import com.paymentplatform.individuals.service.AuthService;
import com.paymentplatform.person.client.model.UserResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class AuthServiceTest {

    private static final String EMAIL = "user@example.com";
    private static final String PASSWORD = "Str@ngPass!";
    private static final UUID USER_UID = UUID.fromString("3d6f3532-8b97-4c7b-8a2a-608b6aeb3a7e");
    private static final String KEYCLOAK_USER_ID = "6d4a6249-75d8-4b8d-aee8-c2f6ddafaa11";
    private static final AuthTokens TOKENS = new AuthTokens("access-token", "refresh-token", 300, "Bearer");

    @Mock
    private PersonGateway personGateway;
    @Mock
    private KeycloakGateway keycloakGateway;
    @Mock
    private JwtDecoder jwtDecoder;

    private SimpleMeterRegistry meterRegistry;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        authService = new AuthService(personGateway, keycloakGateway, jwtDecoder, new AuthMetrics(meterRegistry));
    }

    @Test
    void validRegistrationCallsPersonServiceThenKeycloakAndReturnsTokens() {
        when(personGateway.createUser(EMAIL, "Ivan", "Ivanov")).thenReturn(USER_UID);
        when(keycloakGateway.login(EMAIL, PASSWORD)).thenReturn(TOKENS);

        TokenResponse response = authService.register(registration(" User@Example.com ", PASSWORD, PASSWORD));

        InOrder order = inOrder(personGateway, keycloakGateway);
        order.verify(personGateway).createUser(EMAIL, "Ivan", "Ivanov");
        order.verify(keycloakGateway).createUser(EMAIL, "Ivan", "Ivanov", PASSWORD, USER_UID);
        order.verify(keycloakGateway).login(EMAIL, PASSWORD);
        order.verifyNoMoreInteractions();
        assertThat(response.getUserUid()).isEqualTo(USER_UID);
        assertThat(response.getAccessToken()).isEqualTo("access-token");
        assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
        assertThat(response.getExpiresIn()).isEqualTo(300);
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        assertThat(counter("auth.registration")).isEqualTo(1);
        assertThat(counter("auth.registration", "success")).isEqualTo(1);
        assertThat(counter("auth.registration", "rejected")).isZero();
        assertThat(counter("auth.registration", "failed")).isZero();
    }

    @Test
    void passwordMismatchIsRejectedWithoutExternalCalls() {
        assertThatThrownBy(() -> authService.register(registration(EMAIL, PASSWORD, "Other@Pass1")))
                .isInstanceOfSatisfying(PasswordMismatchException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

        verifyNoInteractions(personGateway, keycloakGateway);
        assertThat(counter("auth.registration", "rejected")).isEqualTo(1);
        assertThat(counter("auth.registration", "failed")).isZero();
    }

    @Test
    void emailConflictInPersonServiceDoesNotReachKeycloak() {
        when(personGateway.createUser(EMAIL, "Ivan", "Ivanov")).thenThrow(new EmailAlreadyExistsException());

        assertThatThrownBy(() -> authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .isInstanceOfSatisfying(EmailAlreadyExistsException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));

        verifyNoInteractions(keycloakGateway);
        assertThat(counter("auth.registration", "rejected")).isEqualTo(1);
        assertThat(counter("auth.registration", "failed")).isZero();
    }

    @Test
    void unavailablePersonServiceDoesNotReachKeycloak() {
        ExternalServiceUnavailableException unavailable = new ExternalServiceUnavailableException("person-service", null);
        when(personGateway.createUser(EMAIL, "Ivan", "Ivanov")).thenThrow(unavailable);

        assertThatThrownBy(() -> authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .isSameAs(unavailable);

        verifyNoInteractions(keycloakGateway);
        assertThat(counter("auth.registration", "failed")).isEqualTo(1);
        assertThat(counter("auth.registration", "rejected")).isZero();
    }

    @Test
    void keycloakFailureAfterDomainUserCreatedIsReportedAsInconsistentRegistration(CapturedOutput output) {
        when(personGateway.createUser(EMAIL, "Ivan", "Ivanov")).thenReturn(USER_UID);
        ExternalServiceUnavailableException keycloakDown = new ExternalServiceUnavailableException("keycloak", null);
        doThrow(keycloakDown).when(keycloakGateway).createUser(EMAIL, "Ivan", "Ivanov", PASSWORD, USER_UID);

        assertThatThrownBy(() -> authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .isInstanceOfSatisfying(InconsistentRegistrationException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.REGISTRATION_INCONSISTENT);
                    assertThat(e.getUserUid()).isEqualTo(USER_UID);
                    assertThat(e.getDetails()).containsExactly("userUid: " + USER_UID);
                    assertThat(e.getCause()).isSameAs(keycloakDown);
                });
        assertThat(output)
                .contains("\"event\":\"REGISTRATION_INCONSISTENT\"", "\"user_uid\":\"" + USER_UID + "\"")
                .doesNotContain(EMAIL, PASSWORD, TOKENS.accessToken(), TOKENS.refreshToken());
        assertThat(counter("auth.registration", "failed")).isEqualTo(1);
        assertThat(counter("auth.registration", "success")).isZero();
        assertThat(counter("auth.registration.inconsistent")).isEqualTo(1);
    }

    @Test
    void tokenRequestFailureAfterKeycloakUserCreatedIsReportedAsKeycloakUnavailable() {
        when(personGateway.createUser(EMAIL, "Ivan", "Ivanov")).thenReturn(USER_UID);
        ExternalServiceUnavailableException keycloakDown = new ExternalServiceUnavailableException("keycloak", null);
        when(keycloakGateway.login(EMAIL, PASSWORD)).thenThrow(keycloakDown);

        assertThatThrownBy(() -> authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .isInstanceOfSatisfying(KeycloakUnavailableException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.KEYCLOAK_UNAVAILABLE);
                    assertThat(e.getCause()).isSameAs(keycloakDown);
                });
        assertThat(counter("auth.registration", "failed")).isEqualTo(1);
        assertThat(counter("auth.registration", "success")).isZero();
        assertThat(counter("auth.registration.inconsistent")).isZero();
    }

    @Test
    void successfulLoginReturnsTokensAndUserUidFromAccessToken() {
        when(keycloakGateway.login(EMAIL, PASSWORD)).thenReturn(TOKENS);
        when(jwtDecoder.decode("access-token")).thenReturn(jwt(Map.of("user_uid", USER_UID.toString())));

        TokenResponse response = authService.login(new LoginRequest("USER@example.com", PASSWORD));

        assertThat(response.getUserUid()).isEqualTo(USER_UID);
        assertThat(response.getAccessToken()).isEqualTo("access-token");
        assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
        assertThat(counter("auth.login")).isEqualTo(1);
        assertThat(counter("auth.login", "success")).isEqualTo(1);
        assertThat(counter("auth.login", "rejected")).isZero();
        assertThat(counter("auth.login", "failed")).isZero();
    }

    @Test
    void wrongPasswordIsRejected() {
        when(keycloakGateway.login(EMAIL, "wrong-password")).thenThrow(new InvalidCredentialsException());

        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong-password")))
                .isInstanceOf(InvalidCredentialsException.class);
        assertThat(counter("auth.login", "rejected")).isEqualTo(1);
        assertThat(counter("auth.login", "failed")).isZero();
    }

    @Test
    void unavailableKeycloakDuringLoginIsFailed() {
        when(keycloakGateway.login(EMAIL, PASSWORD))
                .thenThrow(new ExternalServiceUnavailableException("keycloak", null));

        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD)))
                .isInstanceOf(ExternalServiceUnavailableException.class);
        assertThat(counter("auth.login", "failed")).isEqualTo(1);
        assertThat(counter("auth.login", "rejected")).isZero();
    }

    @Test
    void refreshReturnsNewAccessToken() {
        AuthTokens refreshed = new AuthTokens("new-access-token", "new-refresh-token", 300, null);
        when(keycloakGateway.refresh("refresh-token")).thenReturn(refreshed);
        when(jwtDecoder.decode("new-access-token")).thenReturn(jwt(Map.of("user_uid", USER_UID.toString())));

        TokenResponse response = authService.refresh(new RefreshTokenRequest("refresh-token"));

        assertThat(response.getAccessToken()).isEqualTo("new-access-token");
        assertThat(response.getRefreshToken()).isEqualTo("new-refresh-token");
        assertThat(response.getUserUid()).isEqualTo(USER_UID);
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        assertThat(counter("auth.refresh", "success")).isEqualTo(1);
        assertThat(counter("auth.refresh", "rejected")).isZero();
        assertThat(counter("auth.refresh", "failed")).isZero();
    }

    @Test
    void invalidRefreshTokenIsRejected() {
        when(keycloakGateway.refresh("expired")).thenThrow(new InvalidRefreshTokenException());

        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest("expired")))
                .isInstanceOf(InvalidRefreshTokenException.class);
        assertThat(counter("auth.refresh", "rejected")).isEqualTo(1);
        assertThat(counter("auth.refresh", "failed")).isZero();
    }

    @Test
    void loginWithTokenWithoutUserUidIsExternalServiceError() {
        when(keycloakGateway.login(any(), any())).thenReturn(TOKENS);
        when(jwtDecoder.decode("access-token")).thenReturn(jwt(Map.of("email", EMAIL)));

        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD)))
                .isInstanceOfSatisfying(ExternalServiceException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThat(counter("auth.login", "failed")).isEqualTo(1);
        assertThat(counter("auth.login", "rejected")).isZero();
    }

    @Test
    void refreshWithMalformedUserUidIsExternalServiceError() {
        when(keycloakGateway.refresh("refresh-token")).thenReturn(TOKENS);
        when(jwtDecoder.decode("access-token")).thenReturn(jwt(Map.of("user_uid", "not-a-uuid")));

        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest("refresh-token")))
                .isInstanceOf(ExternalServiceException.class);
        assertThat(counter("auth.refresh", "failed")).isEqualTo(1);
        assertThat(counter("auth.refresh", "rejected")).isZero();
    }

    @Test
    void undecodableAccessTokenFromKeycloakIsExternalServiceError() {
        when(keycloakGateway.login(any(), any())).thenReturn(TOKENS);
        when(jwtDecoder.decode("access-token")).thenThrow(new BadJwtException("malformed"));

        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD)))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void currentUserWithoutUserUidIsUnauthorized() {
        assertThatThrownBy(() -> authService.currentUser(jwt(Map.of("email", EMAIL))))
                .isInstanceOfSatisfying(InvalidAccessTokenException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void currentUserCombinesTokenClaimsWithPersonProfile() {
        Jwt jwt = jwt(Map.of(
                "user_uid", USER_UID.toString(),
                "email", EMAIL,
                "given_name", "StaleName",
                "family_name", "StaleLastName",
                "email_verified", false,
                "realm_access", Map.of("roles", List.of("default-roles-payment-platform", "offline_access",
                        "uma_authorization", "USER"))));
        when(personGateway.getUserById(USER_UID)).thenReturn(user(USER_UID, "Ivan", "Ivanov"));

        CurrentUserResponse me = authService.currentUser(jwt);

        assertThat(me.getUserUid()).isEqualTo(USER_UID);
        assertThat(me.getEmail()).isEqualTo(EMAIL);
        assertThat(me.getFirstName()).isEqualTo("Ivan");
        assertThat(me.getLastName()).isEqualTo("Ivanov");
        assertThat(me.getRoles()).containsExactly("USER");
        assertThat(me.getEmailVerified()).isFalse();
        verify(personGateway).getUserById(USER_UID);
    }

    @Test
    void currentUserWithMissingPersonLogsErrorAndReturnsInternalError(CapturedOutput output) {
        Jwt jwt = jwt(Map.of("user_uid", USER_UID.toString(), "email", EMAIL));
        when(personGateway.getUserById(USER_UID)).thenThrow(new PersonNotFoundException(null));

        assertThatThrownBy(() -> authService.currentUser(jwt))
                .isInstanceOfSatisfying(PersonNotFoundException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                });
        assertThat(output).contains("ERROR")
                .contains("Domain user " + USER_UID + " from valid access token was not found in person-service");
    }

    private static RegistrationRequest registration(String email, String password, String confirmPassword) {
        return new RegistrationRequest(email, password, confirmPassword, "Ivan", "Ivanov");
    }

    private static UserResponse user(UUID userUid, String firstName, String lastName) {
        OffsetDateTime now = OffsetDateTime.now();
        return new UserResponse(userUid, EMAIL, firstName, lastName, false, now, now);
    }

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject(KEYCLOAK_USER_ID)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300));
        claims.forEach(builder::claim);
        return builder.build();
    }

    private double counter(String name) {
        return meterRegistry.find(name).counters().stream().mapToDouble(counter -> counter.count()).sum();
    }

    private double counter(String name, String result) {
        return meterRegistry.get(name).tag("result", result).counter().count();
    }
}
