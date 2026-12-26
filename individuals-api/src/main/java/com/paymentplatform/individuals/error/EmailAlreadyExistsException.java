package com.paymentplatform.individuals.error;

import org.springframework.http.HttpStatus;

public class EmailAlreadyExistsException extends ApiException {

    public EmailAlreadyExistsException() {
        super(HttpStatus.CONFLICT, ErrorCode.EMAIL_ALREADY_EXISTS, "Пользователь с таким email уже существует");
    }
}
