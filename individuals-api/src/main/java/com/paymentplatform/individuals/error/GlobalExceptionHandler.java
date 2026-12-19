package com.paymentplatform.individuals.error;

import com.paymentplatform.individuals.api.model.Problem;
import com.paymentplatform.individuals.logging.LogContext;
import com.paymentplatform.individuals.metrics.AuthMetrics;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ErrorResponseFactory errorResponseFactory;
    private final AuthMetrics metrics;

    public GlobalExceptionHandler(ErrorResponseFactory errorResponseFactory, AuthMetrics metrics) {
        this.errorResponseFactory = errorResponseFactory;
        this.metrics = metrics;
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Problem> handleApiException(ApiException ex, HttpServletRequest request) {
        LogContext.putErrorCode(request, ex.getErrorCode());
        if (ex.getStatus().is5xxServerError()) {
            log.atWarn().setCause(ex).addKeyValue(LogContext.ERROR_CODE, ex.getErrorCode())
                    .log("Request failed: {}", ex.getMessage());
        } else {
            log.atInfo().addKeyValue(LogContext.ERROR_CODE, ex.getErrorCode())
                    .log("Request rejected: {}", ex.getMessage());
        }
        return respond(request, ex.getStatus(), ex.getErrorCode().name(), ex.getMessage(), ex.getDetails());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Problem> handleUnexpected(Exception ex, HttpServletRequest request) {
        LogContext.putErrorCode(request, ErrorCode.INTERNAL_ERROR);
        log.atError().setCause(ex).addKeyValue(LogContext.ERROR_CODE, ErrorCode.INTERNAL_ERROR).log("Unexpected error");
        return respond(request, HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR.name(),
                "Внутренняя ошибка сервиса", List.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest webRequest) {
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .sorted()
                .toList();
        return validationError(details, request(webRequest));
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest webRequest) {
        return validationError(List.of("Тело запроса отсутствует или не является корректным JSON"), request(webRequest));
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body,
                                                             HttpHeaders headers, HttpStatusCode statusCode,
                                                             WebRequest webRequest) {
        HttpServletRequest request = request(webRequest);
        String error = statusCode instanceof HttpStatus status ? status.name() : String.valueOf(statusCode.value());
        LogContext.putErrorCode(request, error);
        if (statusCode.is4xxClientError()) {
            recordRejection(request);
        }
        Problem response = errorResponseFactory.create(request, statusCode, error, ex.getMessage(), List.of());
        return ResponseEntity.status(statusCode)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(response);
    }

    private ResponseEntity<Object> validationError(List<String> details, HttpServletRequest request) {
        LogContext.putErrorCode(request, ErrorCode.VALIDATION_FAILED);
        recordRejection(request);
        Problem response = errorResponseFactory.create(request, HttpStatus.BAD_REQUEST,
                ErrorCode.VALIDATION_FAILED.name(), "Ошибка валидации запроса", details);
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(response);
    }

    private ResponseEntity<Problem> respond(HttpServletRequest request, HttpStatus status, String error,
                                            String message, List<String> details) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(errorResponseFactory.create(request, status, error, message, details));
    }

    private void recordRejection(HttpServletRequest request) {
        switch (request.getRequestURI()) {
            case "/api/v1/auth/registration" -> metrics.registrationRejected();
            case "/api/v1/auth/login" -> metrics.loginRejected();
            case "/api/v1/auth/refresh-token" -> metrics.refreshRejected();
            default -> {
            }
        }
    }

    private static HttpServletRequest request(WebRequest request) {
        return ((ServletWebRequest) request).getRequest();
    }
}
