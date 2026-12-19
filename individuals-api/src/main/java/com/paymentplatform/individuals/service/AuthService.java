package com.paymentplatform.individuals.service;

import com.paymentplatform.individuals.api.model.CurrentUserResponse;
import com.paymentplatform.individuals.api.model.LoginRequest;
import com.paymentplatform.individuals.api.model.RefreshTokenRequest;
import com.paymentplatform.individuals.api.model.RegistrationRequest;
import com.paymentplatform.individuals.api.model.TokenResponse;
import com.paymentplatform.individuals.error.ApiException;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.InconsistentRegistrationException;
import com.paymentplatform.individuals.error.InvalidAccessTokenException;
import com.paymentplatform.individuals.error.KeycloakUnavailableException;
import com.paymentplatform.individuals.error.PasswordMismatchException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.gateway.PersonGateway;
import com.paymentplatform.individuals.keycloak.KeycloakCalls;
import com.paymentplatform.individuals.keycloak.KeycloakGateway;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import com.paymentplatform.individuals.logging.LogContext;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import com.paymentplatform.individuals.security.KeycloakJwtClaims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.Locale;
import java.util.UUID;

/**
 * Оркестрация регистрации и аутентификации.
 * <p>
 * Регистрация: person-service (доменный пользователь, {@code userUid}) -> Keycloak (учётная запись,
 * пароль, атрибут {@code user_uid}) -> вход через token endpoint. В бизнес-слое используется только
 * доменный {@code userUid}; идентификатор Keycloak остаётся технической связкой.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final PersonGateway personGateway;
    private final KeycloakGateway keycloakGateway;
    private final ReactiveJwtDecoder jwtDecoder;
    private final AuthMetrics metrics;

    public AuthService(PersonGateway personGateway, KeycloakGateway keycloakGateway, ReactiveJwtDecoder jwtDecoder,
                       AuthMetrics metrics) {
        this.personGateway = personGateway;
        this.keycloakGateway = keycloakGateway;
        this.jwtDecoder = jwtDecoder;
        this.metrics = metrics;
    }

    public Mono<TokenResponse> register(RegistrationRequest request) {
        return Mono.defer(() -> doRegister(request))
                .doOnSuccess(response -> metrics.registrationSuccess())
                .doOnError(e -> {
                    if (isRejected(e)) {
                        metrics.registrationRejected();
                    } else {
                        metrics.registrationFailed();
                    }
                });
    }

    public Mono<TokenResponse> login(LoginRequest request) {
        return Mono.defer(() -> keycloakGateway.login(normalizeEmail(request.getEmail()), request.getPassword()))
                .flatMap(this::toTokenResponse)
                .doOnSuccess(response -> metrics.loginSuccess())
                .doOnError(e -> {
                    if (isRejected(e)) {
                        metrics.loginRejected();
                    } else {
                        metrics.loginFailed();
                    }
                });
    }

    public Mono<TokenResponse> refresh(RefreshTokenRequest request) {
        return Mono.defer(() -> keycloakGateway.refresh(request.getRefreshToken()))
                .flatMap(this::toTokenResponse)
                .doOnSuccess(response -> metrics.refreshSuccess())
                .doOnError(e -> {
                    if (isRejected(e)) {
                        metrics.refreshRejected();
                    } else {
                        metrics.refreshFailed();
                    }
                });
    }

    /**
     * Токен без корректного {@code user_uid} отклоняется ещё в {@code SecurityConfig}; проверка здесь
     * защищает от вызова в обход этого конвертера.
     */
    public Mono<CurrentUserResponse> currentUser(Jwt jwt) {
        UUID userUid = KeycloakJwtClaims.userUid(jwt).orElse(null);
        if (userUid == null) {
            return Mono.error(new InvalidAccessTokenException());
        }
        return LogContext.putUserUid(userUid)
                .then(personGateway.getPersonByUserUid(userUid))
                .doOnError(PersonNotFoundException.class, e -> log.atError()
                        .setCause(e)
                        .addKeyValue("event", "PERSON_NOT_FOUND")
                        .addKeyValue(LogContext.USER_UID, userUid)
                        .log("Domain user {} from valid access token was not found in person-service", userUid))
                .map(person -> new CurrentUserResponse()
                        .userId(userUid)
                        .email(jwt.getClaimAsString("email"))
                        .firstName(person.getFirstName())
                        .lastName(person.getLastName())
                        .roles(KeycloakJwtClaims.realmRoles(jwt))
                        .emailVerified(Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))));
    }

    private Mono<TokenResponse> doRegister(RegistrationRequest request) {
        if (!request.getPassword().equals(request.getConfirmPassword())) {
            return Mono.error(new PasswordMismatchException());
        }
        String email = normalizeEmail(request.getEmail());
        return personGateway.registerPerson(email, request.getFirstName(), request.getLastName())
                .flatMap(userUid -> LogContext.putUserUid(userUid)
                        .then(registerInKeycloak(email, request, userUid)));
    }

    private Mono<TokenResponse> registerInKeycloak(String email, RegistrationRequest request, UUID userUid) {
        return keycloakGateway.createUser(email, request.getFirstName(), request.getLastName(), request.getPassword(), userUid)
                .onErrorMap(e -> {
                    metrics.registrationInconsistent();
                    log.atError()
                            .setCause(e)
                            .addKeyValue("event", "REGISTRATION_INCONSISTENT")
                            .addKeyValue("user_uid", userUid)
                            .log("Domain user {} created in person-service, but Keycloak registration failed", userUid);
                    return new InconsistentRegistrationException(userUid, e);
                })
                .then(Mono.defer(() -> keycloakGateway.login(email, request.getPassword())))
                .doOnNext(tokens -> log.atInfo()
                        .addKeyValue(LogContext.USER_UID, userUid)
                        .log("User registered"))
                .onErrorMap(e -> !(e instanceof InconsistentRegistrationException), KeycloakUnavailableException::new)
                .map(tokens -> toTokenResponse(userUid, tokens));
    }

    /**
     * Токен от Keycloak без корректного {@code user_uid} — некорректный ответ внешнего сервиса
     * (не настроен mapper атрибута или атрибут повреждён), а не ошибка клиента.
     */
    private Mono<TokenResponse> toTokenResponse(KeycloakTokenResponse tokens) {
        return jwtDecoder.decode(tokens.accessToken())
                .onErrorMap(JwtException.class, e -> new ExternalServiceException(KeycloakCalls.SERVICE, e))
                .flatMap(jwt -> KeycloakJwtClaims.userUid(jwt)
                        .map(userUid -> LogContext.putUserUid(userUid).thenReturn(toTokenResponse(userUid, tokens)))
                        .orElseGet(() -> Mono.error(new ExternalServiceException(KeycloakCalls.SERVICE,
                                new IllegalStateException("Keycloak access token has missing or malformed "
                                        + KeycloakJwtClaims.USER_UID + " claim")))));
    }

    private static TokenResponse toTokenResponse(UUID userUid, KeycloakTokenResponse tokens) {
        return new TokenResponse(userUid, tokens.accessToken(), tokens.refreshToken(), tokens.expiresIn(),
                tokens.tokenType() != null ? tokens.tokenType() : "Bearer");
    }

    private static boolean isRejected(Throwable error) {
        return error instanceof ApiException apiException && apiException.getStatus().is4xxClientError();
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
