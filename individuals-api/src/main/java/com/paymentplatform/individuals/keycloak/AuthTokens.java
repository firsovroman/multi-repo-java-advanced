package com.paymentplatform.individuals.keycloak;

public record AuthTokens(String accessToken, String refreshToken, long expiresIn, String tokenType) {
}
