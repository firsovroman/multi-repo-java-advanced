package com.paymentplatform.individuals.unit;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.paymentplatform.individuals.config.KeycloakProperties;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.ExternalServiceUnavailableException;
import com.paymentplatform.individuals.error.InvalidCredentialsException;
import com.paymentplatform.individuals.error.InvalidRefreshTokenException;
import com.paymentplatform.individuals.keycloak.AuthTokens;
import com.paymentplatform.individuals.keycloak.KeycloakAdminTokenProvider;
import com.paymentplatform.individuals.keycloak.KeycloakCalls;
import com.paymentplatform.individuals.keycloak.KeycloakGateway;
import com.paymentplatform.individuals.keycloak.KeycloakTokenClient;
import com.paymentplatform.individuals.keycloak.TokenContextHolder;
import com.paymentplatform.individuals.metrics.ExternalCallMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeycloakGatewayTest {

    private static final String TOKEN_PATH = "/realms/payment-platform/protocol/openid-connect/token";
    private static final String USERS_PATH = "/admin/realms/payment-platform/users";
    private static final String TOKEN_JSON = """
            {"access_token":"%s","refresh_token":"refresh","expires_in":300,"token_type":"Bearer","scope":"openid"}""";

    private WireMockServer server;
    private SimpleMeterRegistry meterRegistry;
    private KeycloakGateway gateway;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort().http2PlainDisabled(true));
        server.start();
        RestClient restClient = RestClient.builder().baseUrl(server.baseUrl()).build();
        KeycloakProperties properties =
                new KeycloakProperties(server.baseUrl(), "payment-platform", "individuals-api", "secret");
        meterRegistry = new SimpleMeterRegistry();
        KeycloakCalls calls = new KeycloakCalls(new ExternalCallMetrics(meterRegistry));
        KeycloakTokenClient tokenClient = new KeycloakTokenClient(restClient, properties, calls);
        KeycloakAdminTokenProvider adminTokenProvider = new KeycloakAdminTokenProvider(tokenClient, properties, new TokenContextHolder());
        gateway = new KeycloakGateway(restClient, properties, adminTokenProvider, tokenClient, calls);
    }

    @AfterEach
    void tearDown() {
        if (server.isRunning()) {
            server.stop();
        }
    }

    @Test
    void createUserSendsUserUidAndPasswordInOneRequest() {
        UUID userUid = UUID.randomUUID();
        stubAdminToken();
        server.stubFor(post(USERS_PATH)
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer admin-token"))
                .withRequestBody(matchingJsonPath("$.username", equalTo("user@example.com")))
                .withRequestBody(matchingJsonPath("$.email", equalTo("user@example.com")))
                .withRequestBody(matchingJsonPath("$.enabled", equalTo("true")))
                .withRequestBody(matchingJsonPath("$.attributes.user_uid[0]", equalTo(userUid.toString())))
                .withRequestBody(matchingJsonPath("$.credentials[0].type", equalTo("password")))
                .withRequestBody(matchingJsonPath("$.credentials[0].value", equalTo("Str@ngPass!")))
                .withRequestBody(matchingJsonPath("$.credentials[0].temporary", equalTo("false")))
                .willReturn(created("kc-user-id")));

        assertThatCode(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov", "Str@ngPass!", userUid))
                .doesNotThrowAnyException();
    }

    @Test
    void adminTokenIsCachedBetweenCalls() {
        stubAdminToken();
        server.stubFor(post(USERS_PATH).willReturn(created("kc-user-id")));

        gateway.createUser("user@example.com", "Ivan", "Ivanov", "Str@ngPass!", UUID.randomUUID());
        gateway.createUser("other@example.com", "Petr", "Petrov", "Other@Pass1", UUID.randomUUID());

        server.verify(1, postRequestedFor(urlEqualTo(TOKEN_PATH)));
        server.verify(2, postRequestedFor(urlEqualTo(USERS_PATH)));
    }

    @Test
    void createUserDoesNotRequireLocationHeader() {
        stubAdminToken();
        server.stubFor(post(USERS_PATH).willReturn(aResponse().withStatus(201)));

        assertThatCode(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov", "Str@ngPass!", UUID.randomUUID()))
                .doesNotThrowAnyException();
    }

    @Test
    void createUserConflictIsExternalServiceError() {
        stubAdminToken();
        server.stubFor(post(USERS_PATH).willReturn(status(HttpStatus.CONFLICT.value())));

        assertThatThrownBy(() -> createUser()).isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void forbiddenAdminTokenIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(status(HttpStatus.FORBIDDEN.value())));

        assertThatThrownBy(this::createUser).isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void failedAdminTokenIsNotCached() {
        server.stubFor(tokenRequest().willReturn(serviceUnavailable()));
        assertThatThrownBy(this::createUser).isInstanceOf(ExternalServiceUnavailableException.class);

        server.resetAll();
        stubAdminToken();
        server.stubFor(post(USERS_PATH).willReturn(created("kc-user-id")));

        assertThatCode(this::createUser).doesNotThrowAnyException();
    }

    @Test
    void loginUsesPasswordGrantAndParsesTokenResponse() {
        server.stubFor(tokenRequest()
                .withHeader(HttpHeaders.CONTENT_TYPE, containing("application/x-www-form-urlencoded"))
                .withFormParam("grant_type", equalTo("password"))
                .withFormParam("client_id", equalTo("individuals-api"))
                .withFormParam("client_secret", equalTo("secret"))
                .withFormParam("username", equalTo("user@example.com"))
                .withFormParam("password", equalTo("Str@ngPass!"))
                .willReturn(okJson(TOKEN_JSON.formatted("user-token"))));

        AuthTokens tokens = gateway.login("user@example.com", "Str@ngPass!");

        assertThat(tokens).isEqualTo(new AuthTokens("user-token", "refresh", 300, "Bearer"));
        assertThat(meterRegistry.get(ExternalCallMetrics.KEYCLOAK).tag("operation", "password_grant").timer().count())
                .isEqualTo(1);
    }

    @Test
    void loginWithInvalidCredentialsIsUnauthorized() {
        server.stubFor(tokenRequest().willReturn(aResponse().withStatus(401)
                .withHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .withBody("{\"error\":\"invalid_grant\",\"error_description\":\"Invalid user credentials\"}")));

        assertThatThrownBy(() -> gateway.login("user@example.com", "wrong-password"))
                .isInstanceOf(InvalidCredentialsException.class);
    }

    @Test
    void refreshUsesRefreshTokenGrant() {
        server.stubFor(tokenRequest()
                .withFormParam("grant_type", equalTo("refresh_token"))
                .withFormParam("refresh_token", equalTo("old-refresh"))
                .willReturn(okJson(TOKEN_JSON.formatted("new-token"))));

        assertThat(gateway.refresh("old-refresh").accessToken()).isEqualTo("new-token");
    }

    @Test
    void invalidRefreshTokenIsRejected() {
        server.stubFor(tokenRequest().willReturn(oauthError(HttpStatus.BAD_REQUEST, "invalid_grant")));

        assertThatThrownBy(() -> gateway.refresh("expired")).isInstanceOf(InvalidRefreshTokenException.class);
    }

    @Test
    void loginWithInvalidClientIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(oauthError(HttpStatus.UNAUTHORIZED, "invalid_client")));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void refreshWithInvalidClientIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(oauthError(HttpStatus.UNAUTHORIZED, "invalid_client")));

        assertThatThrownBy(() -> gateway.refresh("old-refresh")).isInstanceOf(ExternalServiceException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unauthorized_client", "invalid_request", "unsupported_grant_type", "invalid_scope"})
    void loginWithClientSideOauthErrorIsExternalServiceError(String error) {
        server.stubFor(tokenRequest().willReturn(oauthError(HttpStatus.BAD_REQUEST, error)));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void rejectionWithoutOauthErrorBodyIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(status(HttpStatus.UNAUTHORIZED.value())));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void keycloakUnavailableIsTranslated() {
        server.stubFor(tokenRequest().willReturn(serviceUnavailable()));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceUnavailableException.class);
    }

    @Test
    void networkErrorIsTranslatedToUnavailable() {
        server.stop();

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceUnavailableException.class);
    }

    @Test
    void unexpectedTokenEndpointErrorIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(status(HttpStatus.TOO_MANY_REQUESTS.value())));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void emptyTokenResponseIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(ok()));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void malformedJsonTokenResponseIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(okJson("{\"access_token\":")));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void unexpectedContentTypeTokenResponseIsExternalServiceError() {
        server.stubFor(tokenRequest().willReturn(ok("<html>proxy error</html>")
                .withHeader(HttpHeaders.CONTENT_TYPE, "text/html")));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"expires_in\":300,\"token_type\":\"Bearer\"}",
            "{\"access_token\":\"\",\"refresh_token\":\"refresh\",\"expires_in\":300}",
            "{\"access_token\":\"user-token\",\"expires_in\":300}",
            "{\"access_token\":\"user-token\",\"refresh_token\":\" \",\"expires_in\":300}",
            "{\"access_token\":\"user-token\",\"refresh_token\":\"refresh\"}",
            "{\"access_token\":\"user-token\",\"refresh_token\":\"refresh\",\"expires_in\":0}",
            "{\"access_token\":\"user-token\",\"refresh_token\":\"refresh\",\"expires_in\":-1}"
    })
    void incompleteUserTokenResponseIsExternalServiceError(String body) {
        server.stubFor(tokenRequest().willReturn(okJson(body)));

        assertThatThrownBy(() -> gateway.login("user@example.com", "Str@ngPass!"))
                .isInstanceOf(ExternalServiceException.class);
        assertThatThrownBy(() -> gateway.refresh("old-refresh")).isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void adminTokenWithoutRefreshTokenIsAccepted() {
        server.stubFor(tokenRequest()
                .withFormParam("grant_type", equalTo("client_credentials"))
                .willReturn(okJson("{\"access_token\":\"admin-token\",\"expires_in\":300,\"token_type\":\"Bearer\"}")));
        server.stubFor(post(USERS_PATH)
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer admin-token"))
                .willReturn(created("kc-user-id")));

        assertThatCode(this::createUser).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"expires_in\":300,\"token_type\":\"Bearer\"}",
            "{\"access_token\":\"admin-token\",\"expires_in\":0}"
    })
    void incompleteAdminTokenResponseIsExternalServiceError(String body) {
        server.stubFor(tokenRequest().willReturn(okJson(body)));

        assertThatThrownBy(this::createUser).isInstanceOf(ExternalServiceException.class);
        server.verify(0, postRequestedFor(urlEqualTo(USERS_PATH)));
    }

    private void createUser() {
        gateway.createUser("user@example.com", "Ivan", "Ivanov", "Str@ngPass!", UUID.randomUUID());
    }

    private MappingBuilder tokenRequest() {
        return post(TOKEN_PATH);
    }

    private static ResponseDefinitionBuilder oauthError(HttpStatus status, String error) {
        return aResponse().withStatus(status.value())
                .withHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .withBody("{\"error\":\"" + error + "\",\"error_description\":\"test\"}");
    }

    private void stubAdminToken() {
        server.stubFor(tokenRequest()
                .withFormParam("grant_type", equalTo("client_credentials"))
                .willReturn(okJson(TOKEN_JSON.formatted("admin-token"))));
    }

    private ResponseDefinitionBuilder created(String keycloakUserId) {
        return aResponse().withStatus(201).withHeader(HttpHeaders.LOCATION, server.baseUrl() + USERS_PATH + "/" + keycloakUserId);
    }
}
