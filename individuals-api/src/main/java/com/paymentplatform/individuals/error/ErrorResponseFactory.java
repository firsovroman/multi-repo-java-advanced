package com.paymentplatform.individuals.error;

import com.paymentplatform.individuals.api.model.Problem;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Собирает ответ RFC 9457 с кодом бизнес-ошибки и traceId текущего запроса.
 */
@Component
public class ErrorResponseFactory {

    private static final String PROBLEM_TYPE_PREFIX = "https://payment-platform.example/problems/";

    private final Tracer tracer;

    public ErrorResponseFactory(Tracer tracer) {
        this.tracer = tracer;
    }

    public Problem create(ServerWebExchange exchange, HttpStatusCode status, String code, String detail,
                          List<String> details) {
        String title = Optional.ofNullable(HttpStatus.resolve(status.value()))
                .map(HttpStatus::getReasonPhrase)
                .orElse("Error");
        return new Problem()
                .type(URI.create(PROBLEM_TYPE_PREFIX + code.toLowerCase(Locale.ROOT).replace('_', '-')))
                .title(title)
                .status(status.value())
                .detail(detail)
                .instance(URI.create(exchange.getRequest().getURI().getRawPath()))
                .code(code)
                .traceId(currentTraceId(exchange))
                .details(details);
    }

    /**
     * Спан HTTP-запроса берётся из наблюдения, привязанного к exchange: в реактивном конвейере
     * ThreadLocal трейсера на текущем потоке может быть не установлен.
     */
    private String currentTraceId(ServerWebExchange exchange) {
        Span span = ServerRequestObservationContext.findCurrent(exchange.getAttributes())
                .<TracingContext>map(context -> context.get(TracingContext.class))
                .map(TracingContext::getSpan)
                .or(() -> Optional.ofNullable(tracer.currentSpan()))
                .orElse(null);
        return span != null ? span.context().traceId() : "";
    }
}
