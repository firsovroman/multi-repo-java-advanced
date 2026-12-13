package com.paymentplatform.sandbox.unit;

import com.paymentplatform.sandbox.controller.PingController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@WebFluxTest(PingController.class)
class PingControllerTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void pingReturnsOkStatus() {
        webTestClient.get()
                .uri("/api/v1/ping")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody().json("{\"status\":\"ok\"}");
    }
}
