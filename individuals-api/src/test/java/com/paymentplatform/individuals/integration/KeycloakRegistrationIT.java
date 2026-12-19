package com.paymentplatform.individuals.integration;

import com.paymentplatform.individuals.api.model.CurrentUserResponse;
import com.paymentplatform.individuals.api.model.LoginRequest;
import com.paymentplatform.individuals.api.model.Problem;
import com.paymentplatform.individuals.api.model.RefreshTokenRequest;
import com.paymentplatform.individuals.api.model.RegistrationRequest;
import com.paymentplatform.individuals.api.model.TokenResponse;
import com.paymentplatform.person.client.model.UserResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class KeycloakRegistrationIT extends AbstractIntegrationTest {

    private static final String PASSWORD = "Str@ngPass!";
    private static final String REGISTRATION_PATH = "/api/v1/users/registration";

    private static Keycloak keycloakAdmin;

    @Autowired
    private JwtDecoder jwtDecoder;

    @BeforeAll
    static void setUpAdminClient() {
        keycloakAdmin = KEYCLOAK.getKeycloakAdminClient();
    }

    @AfterAll
    static void closeAdminClient() {
        keycloakAdmin.close();
    }

    @Test
    void registrationCreatesUserInRealmWithUserUidAttribute() {
        String email = uniqueEmail();
        UUID userUid = stubPersonRegistration(email);

        ResponseEntity<TokenResponse> response = register(email);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getUserUid()).isEqualTo(userUid);
        List<UserRepresentation> users = keycloakAdmin.realm(REALM).users().searchByEmail(email, true);
        assertThat(users).hasSize(1);
        UserRepresentation user = users.getFirst();
        assertThat(user.getFirstName()).isEqualTo("Ivan");
        assertThat(user.getAttributes()).containsEntry("user_uid", List.of(userUid.toString()));
    }

    @Test
    void loginReturnsRealJwtFromTokenEndpoint() {
        String email = uniqueEmail();
        UUID userUid = stubPersonRegistration(email);
        register(email);

        ResponseEntity<TokenResponse> response = http.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, PASSWORD))
                .retrieve()
                .toEntity(TokenResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        TokenResponse tokens = response.getBody();
        assertThat(tokens).isNotNull();
        assertThat(tokens.getUserUid()).isEqualTo(userUid);
        assertThat(tokens.getTokenType()).isEqualToIgnoringCase("Bearer");
        assertThat(tokens.getExpiresIn()).isEqualTo(300);
        Jwt jwt = jwtDecoder.decode(tokens.getAccessToken());
        assertThat(jwt.getIssuer().toString()).endsWith("/realms/" + REALM);
        assertThat(jwt.getClaimAsString("user_uid")).isEqualTo(userUid.toString());
        assertThat(jwt.getClaimAsString("email")).isEqualTo(email);
    }

    @Test
    void loginWithWrongPasswordReturns401() {
        String email = uniqueEmail();
        stubPersonRegistration(email);
        register(email);

        ResponseEntity<Problem> response = http.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, "wrong-password"))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(response.getBody().getTraceId()).isNotBlank();
    }

    @Test
    void refreshTokenReturnsNewAccessToken() {
        String email = uniqueEmail();
        UUID userUid = stubPersonRegistration(email);
        TokenResponse registered = register(email).getBody();
        assertThat(registered).isNotNull();

        ResponseEntity<TokenResponse> response = http.post().uri("/api/v1/auth/refresh-token")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshTokenRequest(registered.getRefreshToken()))
                .retrieve()
                .toEntity(TokenResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getUserUid()).isEqualTo(userUid);
        assertThat(response.getBody().getAccessToken()).isNotBlank().isNotEqualTo(registered.getAccessToken());
    }

    @Test
    void invalidRefreshTokenReturns401() {
        ResponseEntity<Problem> response = http.post().uri("/api/v1/auth/refresh-token")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshTokenRequest("invalid-refresh-token"))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INVALID_REFRESH_TOKEN");
    }

    @Test
    void meReturnsCurrentUserForValidBearerToken() {
        String email = uniqueEmail();
        UUID userUid = stubPersonRegistration(email);
        TokenResponse tokens = register(email).getBody();
        assertThat(tokens).isNotNull();
        stubPerson(userUid, email, "Petr", "Petrov");

        ResponseEntity<CurrentUserResponse> response = http.get().uri("/api/v1/auth/me")
                .headers(headers -> headers.setBearerAuth(tokens.getAccessToken()))
                .retrieve()
                .toEntity(CurrentUserResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        CurrentUserResponse me = response.getBody();
        assertThat(me).isNotNull();
        assertThat(me.getUserUid()).isEqualTo(userUid);
        assertThat(me.getEmail()).isEqualTo(email);
        assertThat(me.getFirstName()).isEqualTo("Petr");
        assertThat(me.getLastName()).isEqualTo("Petrov");
        assertThat(me.getRoles()).containsExactly("USER");
        assertThat(me.getEmailVerified()).isFalse();
    }

    @Test
    void meWithMissingPersonReturns500AndLogsError(CapturedOutput output) {
        String email = uniqueEmail();
        UUID userUid = stubPersonRegistration(email);
        TokenResponse tokens = register(email).getBody();
        assertThat(tokens).isNotNull();
        String path = "/api/v1/users/" + userUid;
        PERSON_SERVICE.stubFor(get(urlEqualTo(path))
                .willReturn(personProblemResponse(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", path)));

        ResponseEntity<Problem> response = http.get().uri("/api/v1/auth/me")
                .headers(headers -> headers.setBearerAuth(tokens.getAccessToken()))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INTERNAL_ERROR");
        assertThat(output).contains("ERROR").contains("PERSON_NOT_FOUND").contains(userUid.toString());
    }

    @Test
    void meWithoutTokenReturns401InErrorFormat() {
        ResponseEntity<Problem> response = http.get().uri("/api/v1/auth/me")
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("UNAUTHORIZED");
        assertThat(response.getBody().getInstance().toString()).isEqualTo("/api/v1/auth/me");
    }

    @Test
    void registrationWithTakenEmailReturns409AndKeycloakUntouched() {
        String email = uniqueEmail();
        PERSON_SERVICE.stubFor(post(urlEqualTo(REGISTRATION_PATH))
                .withRequestBody(containing(email))
                .willReturn(personProblemResponse(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", REGISTRATION_PATH)));

        ResponseEntity<Problem> response = http.post().uri("/api/v1/auth/registration")
                .contentType(MediaType.APPLICATION_JSON)
                .body(registrationRequest(email))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("EMAIL_ALREADY_EXISTS");
        assertThat(keycloakAdmin.realm(REALM).users().searchByEmail(email, true)).isEmpty();
    }

    @Test
    void registrationWithPersonService500Returns503AndKeycloakUntouched() {
        String email = uniqueEmail();
        PERSON_SERVICE.stubFor(post(urlEqualTo(REGISTRATION_PATH))
                .withRequestBody(containing(email))
                .willReturn(personProblemResponse(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", REGISTRATION_PATH)));

        ResponseEntity<Problem> response = http.post().uri("/api/v1/auth/registration")
                .contentType(MediaType.APPLICATION_JSON)
                .body(registrationRequest(email))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("PERSON_SERVICE_UNAVAILABLE");
        assertThat(keycloakAdmin.realm(REALM).users().searchByEmail(email, true)).isEmpty();
    }

    @Test
    void registrationWithDelayedPersonServiceReturns503AndKeycloakUntouched() {
        String email = uniqueEmail();
        UUID userUid = UUID.randomUUID();
        UserResponse user = userResponse(userUid, email, "Ivan", "Ivanov");
        PERSON_SERVICE.stubFor(post(urlEqualTo(REGISTRATION_PATH))
                .withRequestBody(containing(email))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody(JSON.writeValueAsString(user))
                        .withFixedDelay(6000)));

        ResponseEntity<Problem> response = http.post().uri("/api/v1/auth/registration")
                .contentType(MediaType.APPLICATION_JSON)
                .body(registrationRequest(email))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("PERSON_SERVICE_UNAVAILABLE");
        assertThat(keycloakAdmin.realm(REALM).users().searchByEmail(email, true)).isEmpty();
    }

    private static void stubPerson(UUID userUid, String email, String firstName, String lastName) {
        UserResponse user = userResponse(userUid, email, firstName, lastName);
        PERSON_SERVICE.stubFor(get(urlEqualTo("/api/v1/users/" + userUid))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(JSON.writeValueAsString(user))));
    }

    private ResponseEntity<TokenResponse> register(String email) {
        return http.post().uri("/api/v1/auth/registration")
                .contentType(MediaType.APPLICATION_JSON)
                .body(registrationRequest(email))
                .retrieve()
                .toEntity(TokenResponse.class);
    }

    private static RegistrationRequest registrationRequest(String email) {
        return new RegistrationRequest(email, PASSWORD, PASSWORD, "Ivan", "Ivanov");
    }
}
