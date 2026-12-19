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
import com.paymentplatform.individuals.keycloak.KeycloakGateway;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import com.paymentplatform.individuals.service.AuthService;
import com.paymentplatform.person.client.model.PersonResponse;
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
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
    private static final KeycloakTokenResponse TOKENS =
            new KeycloakTokenResponse("access-token", "refresh-token", 300, "Bearer");

    @Mock
    private PersonGateway personGateway;
    @Mock
    private KeycloakGateway keycloakGateway;
    @Mock
    private ReactiveJwtDecoder jwtDecoder;

    private SimpleMeterRegistry meterRegistry;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        authService = new AuthService(personGateway, keycloakGateway, jwtDecoder, new AuthMetrics(meterRegistry));
    }

    @Test
    void validRegistrationCallsPersonServiceThenKeycloakAndReturnsTokens() {
        // UT-REG-001
        when(personGateway.registerPerson(EMAIL, "Ivan", "Ivanov")).thenReturn(Mono.just(USER_UID));
        when(keycloakGateway.createUser(EMAIL, "Ivan", "Ivanov", PASSWORD, USER_UID)).thenReturn(Mono.empty());

        when(keycloakGateway.login(EMAIL, PASSWORD)).thenReturn(Mono.just(TOKENS));

        TokenResponse response = authService.register(registration(" User@Example.com ", PASSWORD, PASSWORD)).block();

        InOrder order = inOrder(personGateway, keycloakGateway);
        order.verify(personGateway).registerPerson(EMAIL, "Ivan", "Ivanov");
        order.verify(keycloakGateway).createUser(EMAIL, "Ivan", "Ivanov", PASSWORD, USER_UID);

        order.verify(keycloakGateway).login(EMAIL, PASSWORD);
        order.verifyNoMoreInteractions();

        assertThat(response).isNotNull();
        assertThat(response.getUserId()).isEqualTo(USER_UID);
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
    void registrationIsLazyUntilSubscribed() {
        authService.register(registration(EMAIL, PASSWORD, PASSWORD));

        verifyNoInteractions(personGateway, keycloakGateway);
        assertThat(counter("auth.registration")).isZero();
    }

    @Test
    void passwordMismatchIsRejectedWithoutExternalCalls() {
        // UT-REG-002
        StepVerifier.create(authService.register(registration(EMAIL, PASSWORD, "Other@Pass1")))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOfSatisfying(PasswordMismatchException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST)))
                .verify();

        verifyNoInteractions(personGateway, keycloakGateway);
        assertThat(counter("auth.registration", "rejected")).isEqualTo(1);
        assertThat(counter("auth.registration", "failed")).isZero();
    }

    @Test
    void emailConflictInPersonServiceDoesNotReachKeycloak() {
        // UT-REG-003
        when(personGateway.registerPerson(EMAIL, "Ivan", "Ivanov")).thenReturn(Mono.error(new EmailAlreadyExistsException()));

        StepVerifier.create(authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOfSatisfying(EmailAlreadyExistsException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT)))
                .verify();

        verifyNoInteractions(keycloakGateway);
        assertThat(counter("auth.registration", "rejected")).isEqualTo(1);
        assertThat(counter("auth.registration", "failed")).isZero();
    }

    @Test
    void keycloakFailureAfterDomainUserCreatedIsReportedAsInconsistentRegistration(CapturedOutput output) {
        // UT-REG-004
        when(personGateway.registerPerson(EMAIL, "Ivan", "Ivanov")).thenReturn(Mono.just(USER_UID));
        ExternalServiceUnavailableException keycloakDown = new ExternalServiceUnavailableException("keycloak", null);
        when(keycloakGateway.createUser(EMAIL, "Ivan", "Ivanov", PASSWORD, USER_UID)).thenReturn(Mono.error(keycloakDown));

        StepVerifier.create(authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOfSatisfying(InconsistentRegistrationException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.REGISTRATION_INCONSISTENT);
                    assertThat(e.getUserUid()).isEqualTo(USER_UID);
                    assertThat(e.getDetails()).containsExactly("userId: " + USER_UID);
                    assertThat(e.getCause()).isSameAs(keycloakDown);
                }))
                .verify();
        assertThat(output)
                .contains("event=\"REGISTRATION_INCONSISTENT\"", "user_uid=\"" + USER_UID + "\"")
                .doesNotContain(EMAIL, PASSWORD, TOKENS.accessToken(), TOKENS.refreshToken());
        assertThat(counter("auth.registration", "failed")).isEqualTo(1);
        assertThat(counter("auth.registration", "success")).isZero();
        assertThat(counter("auth.registration.inconsistent")).isEqualTo(1);
    }

    @Test
    void tokenRequestFailureAfterKeycloakUserCreatedIsReportedAsKeycloakUnavailable() {
        // UT-REG-005
        when(personGateway.registerPerson(EMAIL, "Ivan", "Ivanov")).thenReturn(Mono.just(USER_UID));
        when(keycloakGateway.createUser(EMAIL, "Ivan", "Ivanov", PASSWORD, USER_UID)).thenReturn(Mono.empty());

        ExternalServiceUnavailableException keycloakDown = new ExternalServiceUnavailableException("keycloak", null);
        when(keycloakGateway.login(EMAIL, PASSWORD)).thenReturn(Mono.error(keycloakDown));

        StepVerifier.create(authService.register(registration(EMAIL, PASSWORD, PASSWORD)))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOfSatisfying(KeycloakUnavailableException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.KEYCLOAK_UNAVAILABLE);
                    assertThat(e.getCause()).isSameAs(keycloakDown);
                }))
                .verify();
        assertThat(counter("auth.registration", "failed")).isEqualTo(1);
        assertThat(counter("auth.registration", "success")).isZero();
        assertThat(counter("auth.registration.inconsistent")).isZero();
    }

    @Test
    void successfulLoginReturnsTokensAndUserUidFromAccessToken() {
        // UT-LOG-001
        when(keycloakGateway.login(EMAIL, PASSWORD)).thenReturn(Mono.just(TOKENS));
        when(jwtDecoder.decode("access-token")).thenReturn(Mono.just(jwt(Map.of("user_uid", USER_UID.toString()))));

        StepVerifier.create(authService.login(new LoginRequest("USER@example.com", PASSWORD)))
                .assertNext(response -> {
                    assertThat(response.getUserId()).isEqualTo(USER_UID);
                    assertThat(response.getAccessToken()).isEqualTo("access-token");
                    assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
                })
                .verifyComplete();
        assertThat(counter("auth.login")).isEqualTo(1);
        assertThat(counter("auth.login", "success")).isEqualTo(1);
        assertThat(counter("auth.login", "rejected")).isZero();
        assertThat(counter("auth.login", "failed")).isZero();
    }

    @Test
    void wrongPasswordIsUnauthorized() {
        // UT-LOG-002
        when(keycloakGateway.login(EMAIL, "wrong")).thenReturn(Mono.error(new InvalidCredentialsException()));

        StepVerifier.create(authService.login(new LoginRequest(EMAIL, "wrong")))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOfSatisfying(InvalidCredentialsException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED)))
                .verify();
        assertThat(counter("auth.login")).isEqualTo(1);
        assertThat(counter("auth.login", "rejected")).isEqualTo(1);
        assertThat(counter("auth.login", "failed")).isZero();
    }

    @Test
    void refreshReturnsNewAccessToken() {
        // UT-REF-001
        KeycloakTokenResponse refreshed = new KeycloakTokenResponse("new-access-token", "new-refresh-token", 300, null);
        when(keycloakGateway.refresh("refresh-token")).thenReturn(Mono.just(refreshed));
        when(jwtDecoder.decode("new-access-token")).thenReturn(Mono.just(jwt(Map.of("user_uid", USER_UID.toString()))));

        StepVerifier.create(authService.refresh(new RefreshTokenRequest("refresh-token")))
                .assertNext(response -> {
                    assertThat(response.getAccessToken()).isEqualTo("new-access-token");
                    assertThat(response.getRefreshToken()).isEqualTo("new-refresh-token");
                    assertThat(response.getUserId()).isEqualTo(USER_UID);
                    assertThat(response.getTokenType()).isEqualTo("Bearer");
                })
                .verifyComplete();
        assertThat(counter("auth.refresh")).isEqualTo(1);
        assertThat(counter("auth.refresh", "success")).isEqualTo(1);
        assertThat(counter("auth.refresh", "rejected")).isZero();
        assertThat(counter("auth.refresh", "failed")).isZero();
    }

    @Test
    void invalidRefreshTokenIsPropagated() {
        when(keycloakGateway.refresh("expired")).thenReturn(Mono.error(new InvalidRefreshTokenException()));

        StepVerifier.create(authService.refresh(new RefreshTokenRequest("expired")))
                .expectError(InvalidRefreshTokenException.class)
                .verify();
        assertThat(counter("auth.refresh", "rejected")).isEqualTo(1);
        assertThat(counter("auth.refresh", "failed")).isZero();
    }

    @Test
    void loginWithTokenWithoutUserUidIsExternalServiceError() {
        when(keycloakGateway.login(any(), any())).thenReturn(Mono.just(TOKENS));
        when(jwtDecoder.decode("access-token")).thenReturn(Mono.just(jwt(Map.of("email", EMAIL))));

        StepVerifier.create(authService.login(new LoginRequest(EMAIL, PASSWORD)))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOfSatisfying(ExternalServiceException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY)))
                .verify();
        assertThat(counter("auth.login", "failed")).isEqualTo(1);
        assertThat(counter("auth.login", "rejected")).isZero();
    }

    @Test
    void refreshWithMalformedUserUidIsExternalServiceError() {
        when(keycloakGateway.refresh("refresh-token")).thenReturn(Mono.just(TOKENS));
        when(jwtDecoder.decode("access-token")).thenReturn(Mono.just(jwt(Map.of("user_uid", "not-a-uuid"))));

        StepVerifier.create(authService.refresh(new RefreshTokenRequest("refresh-token")))
                .expectError(ExternalServiceException.class)
                .verify();
        assertThat(counter("auth.refresh", "failed")).isEqualTo(1);
        assertThat(counter("auth.refresh", "rejected")).isZero();
    }

    @Test
    void undecodableAccessTokenFromKeycloakIsExternalServiceError() {
        when(keycloakGateway.login(any(), any())).thenReturn(Mono.just(TOKENS));
        when(jwtDecoder.decode("access-token")).thenReturn(Mono.error(new BadJwtException("malformed")));

        StepVerifier.create(authService.login(new LoginRequest(EMAIL, PASSWORD)))
                .expectError(ExternalServiceException.class)
                .verify();
    }

    @Test
    void currentUserWithoutUserUidIsUnauthorized() {
        StepVerifier.create(authService.currentUser(jwt(Map.of("email", EMAIL))))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOfSatisfying(InvalidAccessTokenException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED)))
                .verify();
    }

    @Test
    void currentUserCombinesTokenClaimsWithPersonProfile() {
        // UT-ME-001
        Jwt jwt = jwt(Map.of(
                "user_uid", USER_UID.toString(),
                "email", EMAIL,
                "given_name", "StaleName",
                "family_name", "StaleLastName",
                "email_verified", false,
                "realm_access", Map.of("roles", List.of("default-roles-payment-platform", "offline_access",
                        "uma_authorization", "USER"))));
        when(personGateway.getPersonByUserUid(USER_UID))
                .thenReturn(Mono.just(new PersonResponse(USER_UID, "person@example.com", "Ivan", "Ivanov", false)));

        CurrentUserResponse me = authService.currentUser(jwt).block();

        assertThat(me).isNotNull();
        assertThat(me.getUserId()).isEqualTo(USER_UID);
        assertThat(me.getEmail()).isEqualTo(EMAIL);
        assertThat(me.getFirstName()).isEqualTo("Ivan");
        assertThat(me.getLastName()).isEqualTo("Ivanov");
        assertThat(me.getRoles()).containsExactly("USER");
        assertThat(me.getEmailVerified()).isFalse();
        verify(personGateway).getPersonByUserUid(USER_UID);
    }

    @Test
    void currentUserWithMissingPersonLogsErrorAndReturnsInternalError(CapturedOutput output) {
        Jwt jwt = jwt(Map.of("user_uid", USER_UID.toString(), "email", EMAIL));
        when(personGateway.getPersonByUserUid(USER_UID))
                .thenReturn(Mono.error(new PersonNotFoundException(null)));

        StepVerifier.create(authService.currentUser(jwt))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOfSatisfying(PersonNotFoundException.class,
                        ex -> {
                            assertThat(ex.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
                            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                        }))
                .verify();

        assertThat(output).contains("ERROR")
                .contains("Domain user " + USER_UID + " from valid access token was not found in person-service");
    }

    private static RegistrationRequest registration(String email, String password, String confirmPassword) {
        return new RegistrationRequest(email, password, confirmPassword, "Ivan", "Ivanov");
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
