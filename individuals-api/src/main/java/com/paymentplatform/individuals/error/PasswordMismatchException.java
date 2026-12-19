package com.paymentplatform.individuals.error;

import org.springframework.http.HttpStatus;

public class PasswordMismatchException extends ApiException {

    public PasswordMismatchException() {
        super(HttpStatus.BAD_REQUEST, ErrorCode.PASSWORDS_DO_NOT_MATCH, "Пароль и подтверждение не совпадают");
    }
}
