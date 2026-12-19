package com.paymentplatform.individuals.keycloak;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Токен service account клиента individuals-api для Admin REST API и вызовов person-service,
 * полученный через client_credentials.
 * <p>
 * Токен хранится в {@link TokenContextHolder} до истечения срока жизни (с запасом {@link #EXPIRY_MARGIN}).
 * Если токена нет или он истёк, параллельные запросы ждут один вызов token endpoint; ошибки не сохраняются.
 */
@Component
public class KeycloakAdminTokenProvider {

    static final Duration EXPIRY_MARGIN = Duration.ofSeconds(30);

    private final KeycloakTokenClient tokenClient;
    private final KeycloakProperties properties;
    private final TokenContextHolder holder;
    private final Clock clock;
    private final AtomicReference<Mono<String>> inFlight = new AtomicReference<>();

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

    public Mono<String> getToken() {
        return Mono.defer(() -> holder.validToken(clock.instant())
                .map(Mono::just)
                .orElseGet(this::requestToken));
    }

    /**
     * Один запрос к token endpoint на всех, кто пришёл, пока токена нет. После завершения (успешного или нет)
     * запрос сбрасывается: следующий вызов либо возьмёт сохранённый токен, либо запросит новый.
     */
    private Mono<String> requestToken() {
        Mono<String> current = inFlight.get();
        if (current != null) {
            return current;
        }
        Mono<String> candidate = Mono.defer(() -> tokenClient.clientCredentials(properties.clientId(), properties.clientSecret()))
                .map(this::store)
                .doFinally(signal -> inFlight.set(null))
                .cache();
        Mono<String> witness = inFlight.compareAndExchange(null, candidate);
        return witness != null ? witness : candidate;
    }

    private String store(KeycloakTokenResponse response) {
        Instant expiresAt = clock.instant().plusSeconds(response.expiresIn()).minus(EXPIRY_MARGIN);
        return holder.store(response.accessToken(), expiresAt);
    }
}
