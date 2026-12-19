package com.paymentplatform.individuals.service;

import com.paymentplatform.individuals.api.model.CurrentUserResponse;
import com.paymentplatform.individuals.api.model.LoginRequest;
import com.paymentplatform.individuals.api.model.RefreshTokenRequest;
import com.paymentplatform.individuals.api.model.RegistrationRequest;
import com.paymentplatform.individuals.api.model.TokenResponse;
import com.paymentplatform.individuals.error.EmailAlreadyExistsException;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.InconsistentRegistrationException;
import com.paymentplatform.individuals.error.InvalidAccessTokenException;
import com.paymentplatform.individuals.error.InvalidCredentialsException;
import com.paymentplatform.individuals.error.InvalidRefreshTokenException;
import com.paymentplatform.individuals.error.KeycloakUnavailableException;
import com.paymentplatform.individuals.error.PasswordMismatchException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.gateway.PersonGateway;
import com.paymentplatform.individuals.keycloak.AuthTokens;
import com.paymentplatform.individuals.keycloak.KeycloakCalls;
import com.paymentplatform.individuals.keycloak.KeycloakGateway;
import com.paymentplatform.individuals.logging.LogContext;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import com.paymentplatform.individuals.security.KeycloakJwtClaims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final PersonGateway personGateway;
    private final KeycloakGateway keycloakGateway;
    private final JwtDecoder jwtDecoder;
    private final AuthMetrics metrics;

    public AuthService(PersonGateway personGateway, KeycloakGateway keycloakGateway, JwtDecoder jwtDecoder,
                       AuthMetrics metrics) {
        this.personGateway = personGateway;
        this.keycloakGateway = keycloakGateway;
        this.jwtDecoder = jwtDecoder;
        this.metrics = metrics;
    }

    public TokenResponse register(RegistrationRequest request) {
        try {
            TokenResponse response = doRegister(request);
            metrics.registrationSuccess();
            return response;
        } catch (RuntimeException e) {
            if (e instanceof PasswordMismatchException || e instanceof EmailAlreadyExistsException) {
                metrics.registrationRejected();
            } else {
                metrics.registrationFailed();
            }
            throw e;
        }
    }

    public TokenResponse login(LoginRequest request) {
        try {
            TokenResponse response = toTokenResponse(keycloakGateway.login(normalizeEmail(request.getEmail()), request.getPassword()));
            metrics.loginSuccess();
            return response;
        } catch (RuntimeException e) {
            if (e instanceof InvalidCredentialsException) {
                metrics.loginRejected();
            } else {
                metrics.loginFailed();
            }
            throw e;
        }
    }

    public TokenResponse refresh(RefreshTokenRequest request) {
        try {
            TokenResponse response = toTokenResponse(keycloakGateway.refresh(request.getRefreshToken()));
            metrics.refreshSuccess();
            return response;
        } catch (RuntimeException e) {
            if (e instanceof InvalidRefreshTokenException) {
                metrics.refreshRejected();
            } else {
                metrics.refreshFailed();
            }
            throw e;
        }
    }

    public CurrentUserResponse currentUser(Jwt jwt) {
        UUID userUid = KeycloakJwtClaims.userUid(jwt).orElseThrow(InvalidAccessTokenException::new);
        LogContext.putUserUid(userUid);
        try {
            var person = personGateway.getUserById(userUid);
            return new CurrentUserResponse()
                    .userUid(userUid)
                    .email(jwt.getClaimAsString("email"))
                    .firstName(person.getFirstName())
                    .lastName(person.getLastName())
                    .roles(KeycloakJwtClaims.realmRoles(jwt))
                    .emailVerified(Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified")));
        } catch (PersonNotFoundException e) {
            log.atError()
                    .setCause(e)
                    .addKeyValue("event", "PERSON_NOT_FOUND")
                    .addKeyValue(LogContext.USER_UID, userUid)
                    .log("Domain user {} from valid access token was not found in person-service", userUid);
            throw e;
        }
    }

    private TokenResponse doRegister(RegistrationRequest request) {
        if (!request.getPassword().equals(request.getConfirmPassword())) {
            throw new PasswordMismatchException();
        }
        String email = normalizeEmail(request.getEmail());
        UUID userUid = personGateway.createUser(email, request.getFirstName(), request.getLastName());
        LogContext.putUserUid(userUid);
        return registerInKeycloak(email, request, userUid);
    }

    private TokenResponse registerInKeycloak(String email, RegistrationRequest request, UUID userUid) {
        try {
            keycloakGateway.createUser(email, request.getFirstName(), request.getLastName(), request.getPassword(), userUid);
        } catch (RuntimeException e) {
            metrics.registrationInconsistent();
            log.atError()
                    .setCause(e)
                    .addKeyValue("event", "REGISTRATION_INCONSISTENT")
                    .addKeyValue("user_uid", userUid)
                    .log("Domain user {} created in person-service, but Keycloak registration failed", userUid);
            throw new InconsistentRegistrationException(userUid, e);
        }

        AuthTokens tokens;
        try {
            tokens = keycloakGateway.login(email, request.getPassword());
        } catch (RuntimeException e) {
            throw new KeycloakUnavailableException(e);
        }
        log.atInfo().addKeyValue(LogContext.USER_UID, userUid).log("User registered");
        return toTokenResponse(userUid, tokens);
    }

    private TokenResponse toTokenResponse(AuthTokens tokens) {
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(tokens.accessToken());
        } catch (JwtException e) {
            throw new ExternalServiceException(KeycloakCalls.SERVICE, e);
        }
        UUID userUid = KeycloakJwtClaims.userUid(jwt).orElseThrow(() -> new ExternalServiceException(KeycloakCalls.SERVICE,
                new IllegalStateException("Keycloak access token has missing or malformed "
                        + KeycloakJwtClaims.USER_UID + " claim")));
        LogContext.putUserUid(userUid);
        return toTokenResponse(userUid, tokens);
    }

    private static TokenResponse toTokenResponse(UUID userUid, AuthTokens tokens) {
        return new TokenResponse(userUid, tokens.accessToken(), tokens.refreshToken(), tokens.expiresIn(),
                tokens.tokenType() != null ? tokens.tokenType() : "Bearer");
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
