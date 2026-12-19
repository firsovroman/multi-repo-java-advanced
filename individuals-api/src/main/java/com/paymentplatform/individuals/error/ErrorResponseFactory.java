package com.paymentplatform.individuals.error;

import com.paymentplatform.individuals.api.model.Problem;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Component
public class ErrorResponseFactory {

    private static final String PROBLEM_TYPE_PREFIX = "https://payment-platform.example/problems/";

    private final Tracer tracer;

    public ErrorResponseFactory(Tracer tracer) {
        this.tracer = tracer;
    }

    public Problem create(HttpServletRequest request, HttpStatusCode status, String code, String detail,
                          List<String> details) {
        String title = Optional.ofNullable(HttpStatus.resolve(status.value()))
                .map(HttpStatus::getReasonPhrase)
                .orElse("Error");
        return new Problem()
                .type(URI.create(PROBLEM_TYPE_PREFIX + code.toLowerCase(Locale.ROOT).replace('_', '-')))
                .title(title)
                .status(status.value())
                .detail(detail)
                .instance(URI.create(request.getRequestURI()))
                .code(code)
                .traceId(currentTraceId())
                .details(details);
    }

    private String currentTraceId() {
        Span span = tracer.currentSpan();
        return span != null ? span.context().traceId() : "";
    }
}
