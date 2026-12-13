package com.paymentplatform.individuals.error;

import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * Keycloak недоступен после завершения регистрации учётной записи.
 */
public class KeycloakUnavailableException extends ApiException {

    public KeycloakUnavailableException(Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.KEYCLOAK_UNAVAILABLE,
                "Keycloak временно недоступен", List.of("service: keycloak"), cause);
    }
}
