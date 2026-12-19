package com.paymentplatform.individuals.keycloak;

import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.ExternalServiceUnavailableException;
import com.paymentplatform.individuals.metrics.ExternalCallMetrics;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.function.Function;
import java.util.function.Supplier;

@Component
public class KeycloakCalls {

    public static final String SERVICE = "keycloak";

    private final ExternalCallMetrics metrics;

    public KeycloakCalls(ExternalCallMetrics metrics) {
        this.metrics = metrics;
    }

    <T> T execute(String operation, Supplier<T> call) {
        return execute(operation, call, e -> new ExternalServiceException(SERVICE, e));
    }

    <T> T execute(String operation, Supplier<T> call,
                  Function<RestClientResponseException, RuntimeException> onClientError) {
        try {
            return metrics.record(ExternalCallMetrics.KEYCLOAK, operation, call);
        } catch (ResourceAccessException e) {
            throw new ExternalServiceUnavailableException(SERVICE, e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()) {
                throw onClientError.apply(e);
            }
            if (e.getStatusCode().is5xxServerError()) {
                throw new ExternalServiceUnavailableException(SERVICE, e);
            }
            throw new ExternalServiceException(SERVICE, e);
        } catch (RestClientException e) {
            throw new ExternalServiceException(SERVICE, e);
        }
    }
}
