package com.paymentplatform.individuals.keycloak;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Локальное хранилище административного токена Keycloak: сам токен и момент, до которого им можно пользоваться.
 * Пока токен действителен, individuals-api не обращается к token endpoint. Потокобезопасно; состояние живёт
 * в памяти процесса и между экземплярами сервиса не разделяется.
 */
@Component
public class TokenContextHolder {

    private final AtomicReference<TokenContext> context = new AtomicReference<>();

    /**
     * Токен, если он есть и ещё действителен в момент {@code now}.
     */
    public Optional<String> validToken(Instant now) {
        TokenContext current = context.get();
        return current != null && current.isValidAt(now) ? Optional.of(current.value()) : Optional.empty();
    }

    /**
     * Сохраняет токен, заменяя предыдущий, и возвращает его значение.
     */
    public String store(String value, Instant expiresAt) {
        context.set(new TokenContext(value, expiresAt));
        return value;
    }

    public void clear() {
        context.set(null);
    }

    private record TokenContext(String value, Instant expiresAt) {

        boolean isValidAt(Instant now) {
            return now.isBefore(expiresAt);
        }
    }
}
