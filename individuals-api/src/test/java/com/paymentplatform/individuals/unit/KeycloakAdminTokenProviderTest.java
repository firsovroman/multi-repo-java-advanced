package com.paymentplatform.individuals.unit;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.keycloak.KeycloakAdminTokenProvider;
import com.paymentplatform.individuals.keycloak.KeycloakTokenClient;
import com.paymentplatform.individuals.keycloak.TokenContextHolder;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

        assertThat(provider.getToken()).isEqualTo("token-1");
        clock.advance(Duration.ofSeconds(200));
        assertThat(provider.getToken()).isEqualTo("token-1");

        assertThat(calls).hasValue(1);
        assertThat(holder.validToken(clock.instant())).contains("token-1");
    }

    @Test
    void requestsNewTokenWhenLifetimeMinusMarginHasPassed() {
        respondWithTokens(300);

        assertThat(provider.getToken()).isEqualTo("token-1");
        clock.advance(Duration.ofSeconds(270));
        assertThat(provider.getToken()).isEqualTo("token-2");

        assertThat(calls).hasValue(2);
    }

    @Test
    void concurrentCallersShareOneTokenRequest() throws Exception {
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        when(tokenClient.clientCredentials(anyString(), anyString())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            requestStarted.countDown();
            assertThat(releaseResponse.await(5, TimeUnit.SECONDS)).isTrue();
            return token("shared", 300);
        });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = executor.submit(provider::getToken);
            assertThat(requestStarted.await(5, TimeUnit.SECONDS)).isTrue();
            Future<String> second = executor.submit(provider::getToken);
            releaseResponse.countDown();

            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("shared");
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo("shared");
            assertThat(calls).hasValue(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void failureIsNotStored() {
        when(tokenClient.clientCredentials(anyString(), anyString())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                throw new ExternalServiceException("keycloak", new IllegalStateException("down"));
            }
            return token("token-2", 300);
        });

        assertThatThrownBy(provider::getToken).isInstanceOf(ExternalServiceException.class);
        assertThat(provider.getToken()).isEqualTo("token-2");
        assertThat(calls).hasValue(2);
    }

    private void respondWithTokens(long expiresIn) {
        when(tokenClient.clientCredentials(anyString(), anyString()))
                .thenAnswer(invocation -> token("token-" + calls.incrementAndGet(), expiresIn));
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
