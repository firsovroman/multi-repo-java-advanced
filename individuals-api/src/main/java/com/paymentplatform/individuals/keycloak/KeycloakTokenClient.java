package com.paymentplatform.individuals.keycloak;

import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.InvalidCredentialsException;
import com.paymentplatform.individuals.error.InvalidRefreshTokenException;
import com.paymentplatform.individuals.keycloak.dto.KeycloakErrorResponse;
import com.paymentplatform.individuals.keycloak.dto.KeycloakTokenResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.function.Function;
import java.util.function.Supplier;

@Component
public class KeycloakTokenClient {

    private static final String TOKEN_PATH = "/realms/{realm}/protocol/openid-connect/token";
    private static final String INVALID_GRANT = "invalid_grant";

    private final RestClient restClient;
    private final KeycloakProperties properties;
    private final KeycloakCalls calls;

    public KeycloakTokenClient(@Qualifier("keycloakRestClient") RestClient restClient, KeycloakProperties properties,
                               KeycloakCalls calls) {
        this.restClient = restClient;
        this.properties = properties;
        this.calls = calls;
    }

    public KeycloakTokenResponse password(String username, String password) {
        MultiValueMap<String, String> form = clientForm("password");
        form.add("username", username);
        form.add("password", password);
        form.add("scope", "openid");
        return requestToken("password_grant", form, true, rejectedAs(InvalidCredentialsException::new));
    }

    public KeycloakTokenResponse refresh(String refreshToken) {
        MultiValueMap<String, String> form = clientForm("refresh_token");
        form.add("refresh_token", refreshToken);
        return requestToken("refresh_token", form, true, rejectedAs(InvalidRefreshTokenException::new));
    }

    public KeycloakTokenResponse clientCredentials(String clientId, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        return requestToken("admin_token", form, false,
                e -> new ExternalServiceException(KeycloakCalls.SERVICE, e));
    }

    private KeycloakTokenResponse requestToken(String operation, MultiValueMap<String, String> form,
                                               boolean refreshTokenRequired,
                                               Function<RestClientResponseException, RuntimeException> onClientError) {
        KeycloakTokenResponse response = calls.execute(operation, () -> restClient.post()
                .uri(TOKEN_PATH, properties.realm())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(KeycloakTokenResponse.class), onClientError);
        if (response == null) {
            throw invalidResponse("empty token response");
        }
        return validate(response, refreshTokenRequired);
    }

    private static KeycloakTokenResponse validate(KeycloakTokenResponse response, boolean refreshTokenRequired) {
        if (!StringUtils.hasText(response.accessToken())) {
            throw invalidResponse("token response without access_token");
        }
        if (refreshTokenRequired && !StringUtils.hasText(response.refreshToken())) {
            throw invalidResponse("token response without refresh_token");
        }
        if (response.expiresIn() <= 0) {
            throw invalidResponse("token response with non-positive expires_in");
        }
        return response;
    }

    private static ExternalServiceException invalidResponse(String reason) {
        return new ExternalServiceException(KeycloakCalls.SERVICE,
                new IllegalStateException("Keycloak returned " + reason));
    }

    private MultiValueMap<String, String> clientForm(String grantType) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", grantType);
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        return form;
    }

    private static Function<RestClientResponseException, RuntimeException> rejectedAs(
            Supplier<RuntimeException> rejection) {
        return e -> isRejection(e) && INVALID_GRANT.equals(oauthError(e))
                ? rejection.get()
                : new ExternalServiceException(KeycloakCalls.SERVICE, e);
    }

    private static boolean isRejection(RestClientResponseException e) {
        return e.getStatusCode().isSameCodeAs(HttpStatus.UNAUTHORIZED)
                || e.getStatusCode().isSameCodeAs(HttpStatus.BAD_REQUEST);
    }

    private static String oauthError(RestClientResponseException e) {
        try {
            KeycloakErrorResponse body = e.getResponseBodyAs(KeycloakErrorResponse.class);
            return body != null ? body.error() : null;
        } catch (RuntimeException decodingFailure) {
            return null;
        }
    }
}
