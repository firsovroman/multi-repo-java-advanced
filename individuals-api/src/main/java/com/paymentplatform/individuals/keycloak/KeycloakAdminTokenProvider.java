package com.paymentplatform.individuals.keycloak;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Component
public class KeycloakAdminTokenProvider {

    static final Duration EXPIRY_MARGIN = Duration.ofSeconds(30);

    private final KeycloakTokenClient tokenClient;
    private final KeycloakProperties properties;
    private final TokenContextHolder holder;
    private final Clock clock;
    private final Object monitor = new Object();

    @Autowired
    public KeycloakAdminTokenProvider(KeycloakTokenClient tokenClient, KeycloakProperties properties,
                                      TokenContextHolder holder) {
        this(tokenClient, properties, holder, Clock.systemUTC());
    }

    public KeycloakAdminTokenProvider(KeycloakTokenClient tokenClient, KeycloakProperties properties,
                                      TokenContextHolder holder, Clock clock) {
        this.tokenClient = tokenClient;
        this.properties = properties;
        this.holder = holder;
        this.clock = clock;
    }

    public String getToken() {
        return holder.validToken(clock.instant()).orElseGet(this::requestToken);
    }

    private String requestToken() {
        synchronized (monitor) {
            return holder.validToken(clock.instant()).orElseGet(() -> {
                KeycloakTokenResponse response = tokenClient.clientCredentials(properties.clientId(), properties.clientSecret());
                return store(response);
            });
        }
    }

    private String store(KeycloakTokenResponse response) {
        Instant expiresAt = clock.instant().plusSeconds(response.expiresIn()).minus(EXPIRY_MARGIN);
        return holder.store(response.accessToken(), expiresAt);
    }
}
