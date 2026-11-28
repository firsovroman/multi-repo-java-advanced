package com.paymentplatform.individuals.config;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;

/**
 * Служебные эндпоинты actuator не наблюдаются: Alloy опрашивает {@code /actuator/prometheus} каждые 15 с,
 * а проверки готовности дёргают {@code /actuator/health}. Без фильтра каждый такой запрос становился бы трассой
 * в Tempo и точкой в {@code http_server_requests}, заслоняя прикладной трафик.
 */
@Configuration(proxyBeanMethods = false)
public class ObservationConfig {

    @Bean
    ObservationPredicate skipActuatorObservations() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext serverContext
                && serverContext.getCarrier().getPath().value().startsWith("/actuator"));
    }
}
