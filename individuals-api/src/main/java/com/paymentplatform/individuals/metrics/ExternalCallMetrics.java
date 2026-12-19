package com.paymentplatform.individuals.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

@Component
public class ExternalCallMetrics {

    public static final String KEYCLOAK = "external.keycloak.requests";
    public static final String PERSON_SERVICE = "external.person.service.requests";

    private final MeterRegistry registry;

    public ExternalCallMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public <T> T record(String timerName, String operation, Supplier<T> call) {
        Timer.Sample sample = Timer.start(registry);
        try {
            T result = call.get();
            stop(sample, timerName, operation, "success");
            return result;
        } catch (RuntimeException e) {
            stop(sample, timerName, operation, "error");
            throw e;
        }
    }

    private void stop(Timer.Sample sample, String timerName, String operation, String outcome) {
        sample.stop(Timer.builder(timerName)
                .tag("operation", operation)
                .tag("outcome", outcome)
                .register(registry));
    }
}
