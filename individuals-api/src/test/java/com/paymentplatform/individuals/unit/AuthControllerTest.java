package com.paymentplatform.individuals.unit;

import com.paymentplatform.individuals.api.model.CurrentUserResponse;
import com.paymentplatform.individuals.api.model.TokenResponse;
import com.paymentplatform.individuals.controller.AuthController;
import com.paymentplatform.individuals.error.EmailAlreadyExistsException;
import com.paymentplatform.individuals.error.ErrorResponseFactory;
import com.paymentplatform.individuals.error.ExternalServiceUnavailableException;
import com.paymentplatform.individuals.error.GlobalExceptionHandler;
import com.paymentplatform.individuals.error.InconsistentRegistrationException;
import com.paymentplatform.individuals.error.InvalidCredentialsException;
import com.paymentplatform.individuals.error.PasswordMismatchException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import com.paymentplatform.individuals.security.JsonSecurityErrorHandler;
import com.paymentplatform.individuals.security.SecurityConfig;
import com.paymentplatform.individuals.service.AuthService;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt;

/**
 * HTTP-контракт контроллера: коды ответов, формат ошибок и защита /me.
 */
@WebFluxTest(AuthController.class)
@Import({SecurityConfig.class, JsonSecurityErrorHandler.class, ErrorResponseFactory.class, GlobalExceptionHandler.class,
        AuthControllerTest.Config.class})
class AuthControllerTest {

    private static final UUID USER_UID = UUID.fromString("3d6f3532-8b97-4c7b-8a2a-608b6aeb3a7e");
    private static final String REGISTRATION = """
            {"email":"user@example.com","password":"Str@ngPass!","confirmPassword":"Str@ngPass!",
             "firstName":"Ivan","lastName":"Ivanov"}""";

    @Autowired
    private WebTestClient webTestClient;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @MockitoBean
    private AuthMetrics authMetrics;

    @Test
    void registrationReturns201WithTokens() {
        when(authService.register(any())).thenReturn(Mono.just(new TokenResponse(USER_UID, "access", "refresh", 300L, "Bearer")));

        post("/api/v1/auth/registration", REGISTRATION)
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.userId").isEqualTo(USER_UID.toString())
                .jsonPath("$.accessToken").isEqualTo("access")
                .jsonPath("$.refreshToken").isEqualTo("refresh")
                .jsonPath("$.expiresIn").isEqualTo(300)
                .jsonPath("$.tokenType").isEqualTo("Bearer");
    }

    @Test
    void passwordMismatchReturns400() {
        // UT-REG-002 на уровне HTTP
        when(authService.register(any())).thenReturn(Mono.error(new PasswordMismatchException()));

        post("/api/v1/auth/registration", REGISTRATION)
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("PASSWORDS_DO_NOT_MATCH")
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.instance").isEqualTo("/api/v1/auth/registration")
                .jsonPath("$.type").exists()
                .jsonPath("$.title").isEqualTo("Bad Request")
                .jsonPath("$.detail").exists()
                .jsonPath("$.traceId").exists();
    }

    @Test
    void invalidRequestReturns400WithValidationDetails() {
        post("/api/v1/auth/registration", "{\"email\":\"not-an-email\",\"password\":\"short\"}")
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED")
                .jsonPath("$.details").isNotEmpty();

        verify(authService, never()).register(any());
        verify(authMetrics).registrationRejected();
    }

    @Test
    void emailAtKeycloakLimitIsAccepted() {
        when(authService.register(any())).thenReturn(Mono.just(new TokenResponse(USER_UID, "access", "refresh", 300L, "Bearer")));

        post("/api/v1/auth/registration", registration(emailOfLength(255)))
                .expectStatus().isCreated();
    }

    @Test
    void emailLongerThanKeycloakLimitReturns400WithoutExternalCalls() {
        // Keycloak ограничивает email 255 символами: длиннее — отказ до person-service, без частичной регистрации
        post("/api/v1/auth/registration", registration(emailOfLength(256)))
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED")
                .jsonPath("$.details[0]").value(detail -> assertThat((String) detail).startsWith("email:"));

        verify(authService, never()).register(any());
    }

    @Test
    void malformedJsonReturns400() {
        post("/api/v1/auth/login", "{")
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED");

        verify(authMetrics).loginRejected();
    }

    @Test
    void emailConflictReturns409() {
        // UT-REG-003 на уровне HTTP
        when(authService.register(any())).thenReturn(Mono.error(new EmailAlreadyExistsException()));

        post("/api/v1/auth/registration", REGISTRATION)
                .expectStatus().isEqualTo(409)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("EMAIL_ALREADY_EXISTS")
                .jsonPath("$.detail").isEqualTo("Пользователь с таким email уже существует");
    }

    @Test
    void personServiceUnavailableReturns503WithSpecificCode() {
        when(authService.register(any())).thenReturn(Mono.error(
                new ExternalServiceUnavailableException("person-service", null)));

        post("/api/v1/auth/registration", REGISTRATION)
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("PERSON_SERVICE_UNAVAILABLE");
    }

    @Test
    void inconsistentRegistrationReturns500WithUserUid() {
        // UT-REG-004 на уровне HTTP
        when(authService.register(any())).thenReturn(Mono.error(new InconsistentRegistrationException(USER_UID,
                new ExternalServiceUnavailableException("keycloak", null))));

        post("/api/v1/auth/registration", REGISTRATION)
                .expectStatus().isEqualTo(500)
                .expectBody()
                .jsonPath("$.code").isEqualTo("REGISTRATION_INCONSISTENT")
                .jsonPath("$.details[0]").isEqualTo("userId: " + USER_UID);
    }

    @Test
    void invalidCredentialsReturn401() {
        // UT-LOG-002 на уровне HTTP
        when(authService.login(any())).thenReturn(Mono.error(new InvalidCredentialsException()));

        post("/api/v1/auth/login", "{\"email\":\"user@example.com\",\"password\":\"wrong\"}")
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void refreshReturns200() {
        when(authService.refresh(any()))
                .thenReturn(Mono.just(new TokenResponse(USER_UID, "new-access", "new-refresh", 300L, "Bearer")));

        post("/api/v1/auth/refresh-token", "{\"refreshToken\":\"refresh\"}")
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.accessToken").isEqualTo("new-access");
    }

    @Test
    void unexpectedErrorReturns500() {
        when(authService.refresh(any())).thenReturn(Mono.error(new IllegalStateException("boom")));

        post("/api/v1/auth/refresh-token", "{\"refreshToken\":\"refresh\"}")
                .expectStatus().is5xxServerError()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INTERNAL_ERROR");
    }

    @Test
    void meWithValidTokenReturnsCurrentUser() {
        // UT-ME-001 на уровне HTTP
        when(authService.currentUser(any(Jwt.class))).thenReturn(Mono.just(new CurrentUserResponse()
                .userId(USER_UID).email("user@example.com")
                .firstName("Ivan").lastName("Ivanov").roles(List.of("USER")).emailVerified(false)));

        webTestClient.mutateWith(mockJwt().jwt(token -> token.subject("kc-id")))
                .get().uri("/api/v1/auth/me")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo(USER_UID.toString())
                .jsonPath("$.keycloakUserId").doesNotExist()
                .jsonPath("$.roles[0]").isEqualTo("USER");
    }

    @Test
    void meWithMissingPersonReturns500() {
        when(authService.currentUser(any(Jwt.class))).thenReturn(Mono.error(new PersonNotFoundException(null)));

        webTestClient.mutateWith(mockJwt())
                .get().uri("/api/v1/auth/me")
                .exchange()
                .expectStatus().isEqualTo(500)
                .expectBody()
                .jsonPath("$.code").isEqualTo("INTERNAL_ERROR");
    }

    @Test
    void meWithoutTokenReturns401() {
        webTestClient.get().uri("/api/v1/auth/me")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("UNAUTHORIZED");
    }

    @Test
    void meWithTokenWithoutUserUidReturns401() {
        when(jwtDecoder.decode("no-user-uid")).thenReturn(Mono.just(bearerJwt(Map.of("email", "user@example.com"))));

        webTestClient.get().uri("/api/v1/auth/me")
                .headers(headers -> headers.setBearerAuth("no-user-uid"))
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("UNAUTHORIZED");

        verify(authService, never()).currentUser(any());
    }

    @Test
    void meWithMalformedUserUidReturns401() {
        when(jwtDecoder.decode("bad-user-uid")).thenReturn(Mono.just(bearerJwt(Map.of("user_uid", "not-a-uuid"))));

        webTestClient.get().uri("/api/v1/auth/me")
                .headers(headers -> headers.setBearerAuth("bad-user-uid"))
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isEqualTo("UNAUTHORIZED");

        verify(authService, never()).currentUser(any());
    }

    @Test
    void meWithValidBearerTokenPassesAuthentication() {
        when(jwtDecoder.decode("valid")).thenReturn(Mono.just(bearerJwt(Map.of("user_uid", USER_UID.toString()))));
        when(authService.currentUser(any(Jwt.class))).thenReturn(Mono.just(new CurrentUserResponse().userId(USER_UID)));

        webTestClient.get().uri("/api/v1/auth/me")
                .headers(headers -> headers.setBearerAuth("valid"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo(USER_UID.toString());
    }

    @Test
    void unknownPathReturnsErrorResponse() {
        webTestClient.mutateWith(mockJwt())
                .get().uri("/api/v1/unknown")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
    }

    private static Jwt bearerJwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "RS256").subject("kc-id")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300));
        claims.forEach(builder::claim);
        return builder.build();
    }

    private static String registration(String email) {
        return REGISTRATION.replace("user@example.com", email);
    }

    /**
     * Синтаксически корректный email заданной длины: локальная часть 64 символа, метки домена не длиннее 63,
     * чтобы отказ был вызван только ограничением длины, а не форматом.
     */
    private static String emailOfLength(int length) {
        String local = "a".repeat(64);
        String tld = ".com";
        int labelsLength = length - local.length() - 1 - tld.length();
        StringBuilder domain = new StringBuilder();
        while (labelsLength > 0) {
            if (!domain.isEmpty()) {
                domain.append('.');
                labelsLength--;
            }
            int label = Math.min(63, labelsLength);
            domain.append("b".repeat(label));
            labelsLength -= label;
        }
        String email = local + "@" + domain + tld;
        assertThat(email).hasSize(length);
        return email;
    }

    private WebTestClient.ResponseSpec post(String uri, String body) {
        return webTestClient.post().uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {

        @Bean
        Tracer tracer() {
            return Tracer.NOOP;
        }
    }
}
