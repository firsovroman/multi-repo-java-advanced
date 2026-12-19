package com.paymentplatform.individuals.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        LogContext logContext = LogContext.attach(request);
        try {
            chain.doFilter(request, response);
        } finally {
            logRequest(request, response, logContext, start);
        }
    }

    private static void logRequest(HttpServletRequest request, HttpServletResponse response,
                                   LogContext logContext, long start) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        int status = response.getStatus();
        LoggingEventBuilder event = log.atInfo()
                .addKeyValue("http.path", path)
                .addKeyValue("http.method", method)
                .addKeyValue("http.status", status)
                .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000);
        if (logContext.userUid() != null) {
            event = event.addKeyValue(LogContext.USER_UID, logContext.userUid());
        }
        if (logContext.errorCode() != null) {
            event = event.addKeyValue(LogContext.ERROR_CODE, logContext.errorCode());
        }
        event.log("HTTP {} {} -> {}", method, path, status);
    }
}
