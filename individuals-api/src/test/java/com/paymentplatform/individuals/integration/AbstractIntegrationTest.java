package com.paymentplatform.individuals.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.paymentplatform.person.client.model.Problem;
import com.paymentplatform.person.client.model.UserResponse;
import dasniko.testcontainers.keycloak.KeycloakContainer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AbstractIntegrationTest.TracingTestConfig.class)
public abstract class AbstractIntegrationTest {

    protected static final String REALM = "payment-platform";
    protected static final JsonMapper JSON = JsonMapper.builder().build();

    protected static final KeycloakContainer KEYCLOAK = new KeycloakContainer("quay.io/keycloak/keycloak:26.8.1")
            .withRealmImportFile("/realm/realm-export.json");

    protected static final WireMockServer PERSON_SERVICE = new WireMockServer(options().dynamicPort().http2PlainDisabled(true));

    static {
        KEYCLOAK.start();
        PERSON_SERVICE.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String keycloakUrl = KEYCLOAK.getAuthServerUrl().replaceAll("/$", "");
        registry.add("app.keycloak.server-url", () -> keycloakUrl);
        registry.add("app.keycloak.issuer-uri", () -> keycloakUrl + "/realms/" + REALM);
        registry.add("spring.http.serviceclient.person-service.base-url", PERSON_SERVICE::baseUrl);
        registry.add("management.tracing.export.otlp.enabled", () -> "false");
        registry.add("management.tracing.sampling.probability", () -> "1.0");
        registry.add("management.opentelemetry.tracing.export.schedule-delay", () -> "50ms");
    }

    @LocalServerPort
    protected int port;

    protected RestClient http;

    @BeforeEach
    void setUpClient() {
        http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                })
                .build();
    }

    protected static UUID stubPersonRegistration(String email) {
        UUID userUid = UUID.randomUUID();
        UserResponse user = userResponse(userUid, email, "Ivan", "Ivanov");
        PERSON_SERVICE.stubFor(post(urlEqualTo("/api/v1/users/registration"))
                .withRequestBody(equalToJson("{\"email\":\"" + email + "\"}", true, true))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody(JSON.writeValueAsString(user))));
        return userUid;
    }

    protected static UserResponse userResponse(UUID userUid, String email, String firstName, String lastName) {
        OffsetDateTime now = OffsetDateTime.now();
        return new UserResponse(userUid, email, firstName, lastName, false, now, now);
    }

    protected static Problem personProblem(HttpStatus status, String code, String instance) {
        return new Problem(URI.create("https://payment-platform.example/problems/"
                        + code.toLowerCase().replace('_', '-')),
                status.getReasonPhrase(), status.value(), status == HttpStatus.NOT_FOUND
                        ? "Пользователь не найден" : "Пользователь с таким email уже существует",
                URI.create(instance), code, "803b448a0489f84084905d3093480352")
                .details(List.of());
    }

    protected static ResponseDefinitionBuilder personProblemResponse(HttpStatus status, String code, String instance) {
        return aResponse()
                .withStatus(status.value())
                .withHeader("Content-Type", "application/problem+json")
                .withBody(JSON.writeValueAsString(personProblem(status, code, instance)));
    }

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TracingTestConfig {

        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }
    }
}
