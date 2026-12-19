package com.paymentplatform.individuals.keycloak;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.keycloak.dto.KeycloakCredentialRepresentation;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import com.paymentplatform.individuals.keycloak.dto.KeycloakUserRepresentation;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class KeycloakGateway {

    public static final String USER_UID_ATTRIBUTE = "user_uid";

    private static final String USERS_PATH = "/admin/realms/{realm}/users";

    private final RestClient restClient;
    private final KeycloakProperties properties;
    private final KeycloakAdminTokenProvider adminTokenProvider;
    private final KeycloakTokenClient tokenClient;
    private final KeycloakCalls calls;

    public KeycloakGateway(@Qualifier("keycloakRestClient") RestClient restClient, KeycloakProperties properties,
                           KeycloakAdminTokenProvider adminTokenProvider, KeycloakTokenClient tokenClient, KeycloakCalls calls) {
        this.restClient = restClient;
        this.properties = properties;
        this.adminTokenProvider = adminTokenProvider;
        this.tokenClient = tokenClient;
        this.calls = calls;
    }

    public void createUser(String email, String firstName, String lastName, String password, UUID userUid) {
        KeycloakUserRepresentation user = new KeycloakUserRepresentation(null, email, email, firstName, lastName,
                true, false, Map.of(USER_UID_ATTRIBUTE, List.of(userUid.toString())),
                List.of(KeycloakCredentialRepresentation.password(password)));
        calls.execute("create_user", () -> restClient.post()
                .uri(USERS_PATH, properties.realm())
                .headers(headers -> headers.setBearerAuth(adminTokenProvider.getToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(user)
                .retrieve()
                .toBodilessEntity());
    }

    public AuthTokens login(String email, String password) {
        return authTokens(tokenClient.password(email, password));
    }

    public AuthTokens refresh(String refreshToken) {
        return authTokens(tokenClient.refresh(refreshToken));
    }

    private static AuthTokens authTokens(KeycloakTokenResponse response) {
        return new AuthTokens(response.accessToken(), response.refreshToken(), response.expiresIn(), response.tokenType());
    }
}
