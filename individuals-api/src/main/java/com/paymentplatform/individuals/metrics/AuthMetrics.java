package com.paymentplatform.individuals.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Прикладные счётчики аутентификации с результатом {@code success}, {@code rejected} или {@code failed}.
 */
@Component
public class AuthMetrics {

    private final Counter registrationSuccess;
    private final Counter registrationRejected;
    private final Counter registrationFailed;
    private final Counter registrationInconsistent;
    private final Counter loginSuccess;
    private final Counter loginRejected;
    private final Counter loginFailed;
    private final Counter refreshSuccess;
    private final Counter refreshRejected;
    private final Counter refreshFailed;

    public AuthMetrics(MeterRegistry registry) {
        registrationSuccess = counter(registry, "auth.registration", "success", "Успешные регистрации");
        registrationRejected = counter(registry, "auth.registration", "rejected", "Отклонённые регистрации");
        registrationFailed = counter(registry, "auth.registration", "failed", "Сбои регистрации");
        registrationInconsistent = Counter.builder("auth.registration.inconsistent")
                .description("Частичные регистрации без учётной записи Keycloak")
                .register(registry);
        loginSuccess = counter(registry, "auth.login", "success", "Успешные входы");
        loginRejected = counter(registry, "auth.login", "rejected", "Отклонённые входы");
        loginFailed = counter(registry, "auth.login", "failed", "Сбои входа");
        refreshSuccess = counter(registry, "auth.refresh", "success", "Успешные обновления токена");
        refreshRejected = counter(registry, "auth.refresh", "rejected", "Отклонённые обновления токена");
        refreshFailed = counter(registry, "auth.refresh", "failed", "Сбои обновления токена");
    }

    private static Counter counter(MeterRegistry registry, String name, String result, String description) {
        return Counter.builder(name).description(description).tag("result", result).register(registry);
    }

    public void registrationSuccess() {
        registrationSuccess.increment();
    }

    public void registrationRejected() {
        registrationRejected.increment();
    }

    public void registrationFailed() {
        registrationFailed.increment();
    }

    public void registrationInconsistent() {
        registrationInconsistent.increment();
    }

    public void loginSuccess() {
        loginSuccess.increment();
    }

    public void loginRejected() {
        loginRejected.increment();
    }

    public void loginFailed() {
        loginFailed.increment();
    }

    public void refreshSuccess() {
        refreshSuccess.increment();
    }

    public void refreshRejected() {
        refreshRejected.increment();
    }

    public void refreshFailed() {
        refreshFailed.increment();
    }
}
