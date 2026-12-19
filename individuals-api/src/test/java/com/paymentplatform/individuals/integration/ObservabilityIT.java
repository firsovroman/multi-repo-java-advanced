package com.paymentplatform.individuals.integration;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.paymentplatform.individuals.api.model.Problem;
import com.paymentplatform.individuals.api.model.RegistrationRequest;
import com.paymentplatform.individuals.security.KeycloakJwtClaims;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@ExtendWith(OutputCaptureExtension.class)
class ObservabilityIT extends AbstractIntegrationTest {

    @Autowired
    private InMemorySpanExporter spanExporter;

    @Autowired
    private JwtDecoder jwtDecoder;

    @Test
    void prometheusEndpointExposesApplicationMetricsAndCountsSuccessfulRegistration() {
        double before = registrationSuccessCount();
        String email = uniqueEmail();
        stubPersonRegistration(email);
        register(email);

        ResponseEntity<String> response = http.get().uri("/actuator/prometheus").retrieve().toEntity(String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody())
                .contains("auth_registration_inconsistent_total")
                .contains("auth_login_total")
                .contains("auth_refresh_total")
                .contains("result=\"rejected\"")
                .contains("result=\"failed\"")
                .contains("external_keycloak_requests_seconds_count")
                .contains("external_person_service_requests_seconds_count");
        assertThat(metricValue(response.getBody(), "auth_registration_total", "success")).isEqualTo(before + 1);
    }

    @Test
    void healthEndpointIsUp() {
        ResponseEntity<String> response = http.get().uri("/actuator/health").retrieve().toEntity(String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void requestCreatesTraceAndPropagatesContextToPersonService() {
        String traceId = registerWithConflict(uniqueEmail());

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            List<SpanData> spans = spanExporter.getFinishedSpanItems().stream()
                    .filter(span -> span.getTraceId().equals(traceId))
                    .toList();
            assertThat(spans).extracting(SpanData::getName)
                    .anyMatch(name -> name.contains("/api/v1/auth/registration"));
            assertThat(spans).hasSizeGreaterThan(1);
        });

        List<LoggedRequest> personRequests = PERSON_SERVICE.findAll(postRequestedFor(urlEqualTo("/api/v1/users/registration")));
        LoggedRequest personRequest = personRequests.stream()
                .filter(request -> request.containsHeader("traceparent") && request.getHeader("traceparent").contains(traceId))
                .findFirst()
                .orElseThrow();
        String authorization = personRequest.getHeader("Authorization");
        assertThat(authorization).startsWith("Bearer ");
        Jwt serviceToken = jwtDecoder.decode(authorization.substring("Bearer ".length()));
        assertThat(serviceToken).isNotNull();
        assertThat(serviceToken.getClaimAsString("azp")).isEqualTo("individuals-api");
        assertThat(KeycloakJwtClaims.realmRoles(serviceToken)).contains("SERVICE");
    }

    @Test
    void logsContainTraceAndSpanIds(CapturedOutput output) {
        String traceId = registerWithConflict(uniqueEmail());

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(output.getOut()).contains(traceId));

        JsonNode requestLog = output.getOut().lines()
                .filter(line -> line.startsWith("{") && line.contains(traceId))
                .map(JSON::readTree)
                .filter(json -> json.path("http").path("status").asInt() == 409)
                .findFirst()
                .orElseThrow();
        assertThat(requestLog.path("service").path("name").asString()).isEqualTo("individuals-api");
        assertThat(requestLog.path("traceId").asString()).isEqualTo(traceId);
        assertThat(requestLog.path("spanId").asString()).matches("[0-9a-f]{16}");
        assertThat(requestLog.path("http").path("path").asString()).isEqualTo("/api/v1/auth/registration");
        assertThat(requestLog.path("http").path("method").asString()).isEqualTo("POST");
        assertThat(requestLog.path("errorCode").asString()).isEqualTo("EMAIL_ALREADY_EXISTS");
    }

    private double registrationSuccessCount() {
        ResponseEntity<String> response = http.get().uri("/actuator/prometheus").retrieve().toEntity(String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return metricValue(response.getBody(), "auth_registration_total", "success");
    }

    private static double metricValue(String prometheus, String metric, String result) {
        return prometheus.lines()
                .filter(line -> line.startsWith(metric + "{") && line.contains("result=\"" + result + "\""))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .findFirst()
                .orElseThrow();
    }

    private String registerWithConflict(String email) {
        String path = "/api/v1/users/registration";
        PERSON_SERVICE.stubFor(post(urlEqualTo(path))
                .withRequestBody(containing(email))
                .willReturn(personProblemResponse(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", path)));

        ResponseEntity<Problem> response = http.post().uri("/api/v1/auth/registration")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RegistrationRequest(email, "Str@ngPass!", "Str@ngPass!", "Ivan", "Ivanov"))
                .retrieve()
                .toEntity(Problem.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        String traceId = response.getBody().getTraceId();
        assertThat(traceId).matches("[0-9a-f]{32}");
        return traceId;
    }

    private void register(String email) {
        ResponseEntity<String> response = http.post().uri("/api/v1/auth/registration")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RegistrationRequest(email, "Str@ngPass!", "Str@ngPass!", "Ivan", "Ivanov"))
                .retrieve()
                .toEntity(String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
