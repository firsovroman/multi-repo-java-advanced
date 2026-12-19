package com.paymentplatform.individuals.error;

import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * Действительный токен ссылается на доменного пользователя, отсутствующего в person-service.
 */
public class PersonNotFoundException extends ApiException {

    public PersonNotFoundException(Throwable cause) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR,
                "Внутренняя ошибка сервиса", List.of(), cause);
    }
}
