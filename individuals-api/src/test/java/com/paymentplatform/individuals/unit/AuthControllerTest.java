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
import com.paymentplatform.individuals.error.KeycloakUnavailableException;
import com.paymentplatform.individuals.error.PasswordMismatchException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import com.paymentplatform.individuals.security.JsonSecurityErrorHandler;
import com.paymentplatform.individuals.security.SecurityConfig;
import com.paymentplatform.individuals.service.AuthService;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, JsonSecurityErrorHandler.class, ErrorResponseFactory.class, GlobalExceptionHandler.class,
        AuthControllerTest.Config.class})
class AuthControllerTest {

    private static final UUID USER_UID = UUID.fromString("3d6f3532-8b97-4c7b-8a2a-608b6aeb3a7e");
    private static final String TRACE_ID = "803b448a0489f84084905d3093480352";
    private static final String REGISTRATION = """
            {"email":"user@example.com","password":"Str@ngPass!","confirmPassword":"Str@ngPass!",
             "firstName":"Ivan","lastName":"Ivanov"}""";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private AuthMetrics authMetrics;

    @Test
    void registrationReturns201WithTokens() throws Exception {
        when(authService.register(any())).thenReturn(new TokenResponse(USER_UID, "access", "refresh", 300L, "Bearer"));

        postJson("/api/v1/auth/registration", REGISTRATION)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userUid").value(USER_UID.toString()))
                .andExpect(jsonPath("$.accessToken").value("access"))
                .andExpect(jsonPath("$.refreshToken").value("refresh"))
                .andExpect(jsonPath("$.expiresIn").value(300))
                .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    @Test
    void passwordMismatchReturns400() throws Exception {
        when(authService.register(any())).thenThrow(new PasswordMismatchException());

        postJson("/api/v1/auth/registration", REGISTRATION)
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("PASSWORDS_DO_NOT_MATCH"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.instance").value("/api/v1/auth/registration"))
                .andExpect(jsonPath("$.type").exists())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.detail").exists())
                .andExpect(jsonPath("$.traceId").exists());
    }

    @Test
    void invalidRequestReturns400WithValidationDetails() throws Exception {
        String body = REGISTRATION.replace("\"firstName\":\"Ivan\",", "");

        postJson("/api/v1/auth/registration", body)
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0]").value(org.hamcrest.Matchers.startsWith("firstName:")));

        verify(authService, never()).register(any());
        verify(authMetrics).registrationRejected();
    }

    @Test
    void emailAtLimitIsAccepted() throws Exception {
        when(authService.register(any())).thenReturn(new TokenResponse(USER_UID, "access", "refresh", 300L, "Bearer"));

        postJson("/api/v1/auth/registration", registration(emailOfLength(254)))
                .andExpect(status().isCreated());
    }

    @Test
    void emailLongerThanLimitReturns400WithoutExternalCalls() throws Exception {
        postJson("/api/v1/auth/registration", registration(emailOfLength(255)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0]").value(org.hamcrest.Matchers.startsWith("email:")));

        verify(authService, never()).register(any());
    }

    @ParameterizedTest
    @ValueSource(ints = {7, 129})
    void loginPasswordOutsideBoundariesIsRejectedBeforeKeycloak(int length) throws Exception {
        String body = "{\"email\":\"user@example.com\",\"password\":\"" + "a".repeat(length) + "\"}";

        postJson("/api/v1/auth/login", body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0]").value(org.hamcrest.Matchers.startsWith("password:")));

        verify(authService, never()).login(any());
        verify(authMetrics).loginRejected();
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        postJson("/api/v1/auth/login", "{")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verify(authMetrics).loginRejected();
    }

    @Test
    void emailConflictReturns409() throws Exception {
        when(authService.register(any())).thenThrow(new EmailAlreadyExistsException());

        postJson("/api/v1/auth/registration", REGISTRATION)
                .andExpect(status().isConflict())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.detail").value("Пользователь с таким email уже существует"));
    }

    @Test
    void personServiceUnavailableReturns503WithSpecificCode() throws Exception {
        when(authService.register(any())).thenThrow(new ExternalServiceUnavailableException("person-service", null));

        postJson("/api/v1/auth/registration", REGISTRATION)
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("PERSON_SERVICE_UNAVAILABLE"));
    }

    @Test
    void keycloakUnavailableAfterAccountCreationReturns503WithTraceId() throws Exception {
        when(authService.register(any())).thenThrow(new KeycloakUnavailableException(null));

        postJson("/api/v1/auth/registration", REGISTRATION)
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("KEYCLOAK_UNAVAILABLE"))
                .andExpect(jsonPath("$.traceId").value(TRACE_ID));
    }

    @Test
    void inconsistentRegistrationReturns500WithUserUid() throws Exception {
        when(authService.register(any())).thenThrow(new InconsistentRegistrationException(USER_UID,
                new ExternalServiceUnavailableException("keycloak", null)));

        postJson("/api/v1/auth/registration", REGISTRATION)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("REGISTRATION_INCONSISTENT"))
                .andExpect(jsonPath("$.details[0]").value("userUid: " + USER_UID));
    }

    @Test
    void invalidCredentialsReturn401() throws Exception {
        when(authService.login(any())).thenThrow(new InvalidCredentialsException());

        postJson("/api/v1/auth/login", "{\"email\":\"user@example.com\",\"password\":\"wrong-password\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void refreshReturns200() throws Exception {
        when(authService.refresh(any())).thenReturn(new TokenResponse(USER_UID, "new-access", "new-refresh", 300L, "Bearer"));

        postJson("/api/v1/auth/refresh-token", "{\"refreshToken\":\"refresh\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("new-access"));
    }

    @Test
    void unexpectedErrorReturns500() throws Exception {
        when(authService.refresh(any())).thenThrow(new IllegalStateException("boom"));

        postJson("/api/v1/auth/refresh-token", "{\"refreshToken\":\"refresh\"}")
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void meWithValidTokenReturnsCurrentUserWithoutKeycloakIdentifiers() throws Exception {
        when(authService.currentUser(any(Jwt.class))).thenReturn(new CurrentUserResponse()
                .userUid(USER_UID).email("user@example.com")
                .firstName("Ivan").lastName("Ivanov").roles(List.of("USER")).emailVerified(false));

        mockMvc.perform(get("/api/v1/auth/me").with(jwt().jwt(token -> token.subject("kc-id")
                        .claim("user_uid", USER_UID.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userUid").value(USER_UID.toString()))
                .andExpect(jsonPath("$.keycloakUserId").doesNotExist())
                .andExpect(jsonPath("$.sub").doesNotExist())
                .andExpect(jsonPath("$.roles[0]").value("USER"));
    }

    @Test
    void meWithMissingPersonReturns500() throws Exception {
        when(authService.currentUser(any(Jwt.class))).thenThrow(new PersonNotFoundException(null));

        mockMvc.perform(get("/api/v1/auth/me").with(jwt().jwt(token -> token.claim("user_uid", USER_UID.toString()))))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void meWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void meWithTokenWithoutUserUidReturns401() throws Exception {
        when(jwtDecoder.decode("no-user-uid")).thenReturn(bearerJwt(Map.of("email", "user@example.com")));

        mockMvc.perform(get("/api/v1/auth/me").headers(headers -> headers.setBearerAuth("no-user-uid")))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        verify(authService, never()).currentUser(any());
    }

    @Test
    void meWithMalformedUserUidReturns401() throws Exception {
        when(jwtDecoder.decode("bad-user-uid")).thenReturn(bearerJwt(Map.of("user_uid", "not-a-uuid")));

        mockMvc.perform(get("/api/v1/auth/me").headers(headers -> headers.setBearerAuth("bad-user-uid")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        verify(authService, never()).currentUser(any());
    }

    @Test
    void meWithValidBearerTokenPassesAuthentication() throws Exception {
        when(jwtDecoder.decode("valid")).thenReturn(bearerJwt(Map.of("user_uid", USER_UID.toString())));
        when(authService.currentUser(any(Jwt.class))).thenReturn(new CurrentUserResponse().userUid(USER_UID));

        mockMvc.perform(get("/api/v1/auth/me").headers(headers -> headers.setBearerAuth("valid")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userUid").value(USER_UID.toString()));
    }

    @Test
    void unknownPathReturnsErrorResponse() throws Exception {
        mockMvc.perform(get("/api/v1/unknown").with(jwt().jwt(token -> token.claim("user_uid", USER_UID.toString()))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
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

    private ResultActions postJson(String uri, String body) throws Exception {
        return mockMvc.perform(post(uri).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {

        @Bean
        Tracer tracer() {
            Tracer tracer = mock(Tracer.class);
            Span span = mock(Span.class);
            TraceContext traceContext = mock(TraceContext.class);
            when(tracer.currentSpan()).thenReturn(span);
            when(span.context()).thenReturn(traceContext);
            when(traceContext.traceId()).thenReturn(TRACE_ID);
            return tracer;
        }
    }
}
