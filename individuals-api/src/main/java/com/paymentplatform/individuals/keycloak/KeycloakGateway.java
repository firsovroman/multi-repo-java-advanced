package com.paymentplatform.individuals.keycloak;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.keycloak.dto.KeycloakCredentialRepresentation;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import com.paymentplatform.individuals.keycloak.dto.KeycloakUserRepresentation;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Шлюз к Keycloak: учётные записи (Admin REST API) и токены (OIDC token endpoint).
 * Внутренний идентификатор Keycloak остаётся внутри шлюза.
 */
@Component
public class KeycloakGateway {

    public static final String USER_UID_ATTRIBUTE = "user_uid";

    private static final String USERS_PATH = "/admin/realms/{realm}/users";

    private final WebClient webClient;
    private final KeycloakProperties properties;
    private final KeycloakAdminTokenProvider adminTokenProvider;
    private final KeycloakTokenClient tokenClient;
    private final KeycloakCalls calls;

    public KeycloakGateway(@Qualifier("keycloakWebClient") WebClient webClient, KeycloakProperties properties,
                           KeycloakAdminTokenProvider adminTokenProvider, KeycloakTokenClient tokenClient, KeycloakCalls calls) {
        this.webClient = webClient;
        this.properties = properties;
        this.adminTokenProvider = adminTokenProvider;
        this.tokenClient = tokenClient;
        this.calls = calls;
    }

    /**
     * Создаёт включённую учётную запись с атрибутом {@code user_uid} и постоянным паролем одним запросом.
     */
    public Mono<Void> createUser(String email, String firstName, String lastName, String password, UUID userUid) {
        KeycloakUserRepresentation user = new KeycloakUserRepresentation(null, email, email, firstName, lastName,
                true, false, Map.of(USER_UID_ATTRIBUTE, List.of(userUid.toString())),
                List.of(KeycloakCredentialRepresentation.password(password)));
        return calls.execute("create_user", adminTokenProvider.getToken().flatMap(token -> webClient.post()
                        .uri(USERS_PATH, properties.realm())
                        .headers(headers -> headers.setBearerAuth(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(user)
                        .retrieve()
                        .toBodilessEntity()))
                .then();
    }

    public Mono<KeycloakTokenResponse> login(String email, String password) {
        return tokenClient.password(email, password);
    }

    public Mono<KeycloakTokenResponse> refresh(String refreshToken) {
        return tokenClient.refresh(refreshToken);
    }

}
