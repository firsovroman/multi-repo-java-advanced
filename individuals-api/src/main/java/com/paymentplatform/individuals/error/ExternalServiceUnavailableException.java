package com.paymentplatform.individuals.error;

import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * Внешняя система недоступна: сетевой сбой, таймаут или ответ 5xx.
 */
public class ExternalServiceUnavailableException extends ApiException {

    public ExternalServiceUnavailableException(String service, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, errorCode(service),
                "Внешний сервис временно недоступен", List.of("service: " + service), cause);
    }

    private static ErrorCode errorCode(String service) {
        return switch (service) {
            case "person-service" -> ErrorCode.PERSON_SERVICE_UNAVAILABLE;
            case "keycloak" -> ErrorCode.KEYCLOAK_UNAVAILABLE;
            default -> ErrorCode.EXTERNAL_SERVICE_UNAVAILABLE;
        };
    }
}
