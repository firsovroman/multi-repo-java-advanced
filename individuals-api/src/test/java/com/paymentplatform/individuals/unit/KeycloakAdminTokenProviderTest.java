package com.paymentplatform.individuals.unit;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.keycloak.KeycloakAdminTokenProvider;
import com.paymentplatform.individuals.keycloak.KeycloakTokenClient;
import com.paymentplatform.individuals.keycloak.TokenContextHolder;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Хранение административного токена: к token endpoint ходим, только когда токена нет или он истёк.
 */
class KeycloakAdminTokenProviderTest {

    private static final KeycloakProperties PROPERTIES =
            new KeycloakProperties("http://keycloak", "payment-platform", "individuals-api", "secret");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-28T10:00:00Z"));
    private final AtomicInteger calls = new AtomicInteger();
    private KeycloakTokenClient tokenClient;
    private TokenContextHolder holder;
    private KeycloakAdminTokenProvider provider;

    @BeforeEach
    void setUp() {
        tokenClient = mock(KeycloakTokenClient.class);
        holder = new TokenContextHolder();
        provider = new KeycloakAdminTokenProvider(tokenClient, PROPERTIES, holder, clock);
    }

    @Test
    void reusesTokenWhileItIsValid() {
        respondWithTokens(300);

        StepVerifier.create(provider.getToken()).expectNext("token-1").verifyComplete();
        clock.advance(Duration.ofSeconds(200));
        StepVerifier.create(provider.getToken()).expectNext("token-1").verifyComplete();

        assertThat(calls).hasValue(1);
        assertThat(holder.validToken(clock.instant())).contains("token-1");
    }

    @Test
    void requestsNewTokenWhenLifetimeMinusMarginHasPassed() {
        respondWithTokens(300);

        StepVerifier.create(provider.getToken()).expectNext("token-1").verifyComplete();
        // 300 с жизни минус 30 с запаса
        clock.advance(Duration.ofSeconds(270));
        StepVerifier.create(provider.getToken()).expectNext("token-2").verifyComplete();

        assertThat(calls).hasValue(2);
    }

    @Test
    void concurrentCallersShareOneTokenRequest() {
        Sinks.One<KeycloakTokenResponse> response = Sinks.one();
        when(tokenClient.clientCredentials(anyString(), anyString())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            return response.asMono();
        });

        Mono<String> first = provider.getToken();
        Mono<String> second = provider.getToken();
        StepVerifier.create(Mono.zip(first, second))
                .then(() -> response.tryEmitValue(token("shared", 300)))
                .assertNext(both -> assertThat(both.getT1()).isEqualTo("shared").isEqualTo(both.getT2()))
                .verifyComplete();

        assertThat(calls).hasValue(1);
    }

    @Test
    void failureIsNotStored() {
        when(tokenClient.clientCredentials(anyString(), anyString())).thenAnswer(invocation -> calls.incrementAndGet() == 1
                ? Mono.error(new ExternalServiceException("keycloak", new IllegalStateException("down")))
                : Mono.just(token("token-2", 300)));

        StepVerifier.create(provider.getToken()).expectError(ExternalServiceException.class).verify();
        StepVerifier.create(provider.getToken()).expectNext("token-2").verifyComplete();

        assertThat(calls).hasValue(2);
    }

    private void respondWithTokens(long expiresIn) {
        when(tokenClient.clientCredentials(anyString(), anyString()))
                .thenAnswer(invocation -> Mono.just(token("token-" + calls.incrementAndGet(), expiresIn)));
    }

    private static KeycloakTokenResponse token(String value, long expiresIn) {
        return new KeycloakTokenResponse(value, null, expiresIn, "Bearer");
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
