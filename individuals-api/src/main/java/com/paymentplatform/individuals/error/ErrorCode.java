package com.paymentplatform.individuals.error;

/**
 * Коды бизнес-ошибок: возвращаются в расширении {@code code} Problem и пишутся в журнал.
 */
public enum ErrorCode {
    VALIDATION_FAILED,
    PASSWORDS_DO_NOT_MATCH,
    UNAUTHORIZED,
    FORBIDDEN,
    INVALID_CREDENTIALS,
    INVALID_REFRESH_TOKEN,
    EMAIL_ALREADY_EXISTS,
    REGISTRATION_INCONSISTENT,
    PERSON_SERVICE_UNAVAILABLE,
    KEYCLOAK_UNAVAILABLE,
    EXTERNAL_SERVICE_ERROR,
    EXTERNAL_SERVICE_UNAVAILABLE,
    INTERNAL_ERROR
}
