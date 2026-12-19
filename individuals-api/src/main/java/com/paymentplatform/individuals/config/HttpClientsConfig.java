package com.paymentplatform.individuals.config;

import com.paymentplatform.individuals.keycloak.KeycloakAdminTokenProvider;
import com.paymentplatform.person.client.api.UsersApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.HttpServiceGroup;
import org.springframework.web.service.registry.ImportHttpServices;

@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "person-service", types = UsersApi.class, clientType = HttpServiceGroup.ClientType.REST_CLIENT)
public class HttpClientsConfig {

    @Bean
    RestClient keycloakRestClient(RestClient.Builder builder, KeycloakProperties properties) {
        return builder.baseUrl(properties.serverUrl()).build();
    }

    @Bean
    RestClientHttpServiceGroupConfigurer personServiceAuthorization(KeycloakAdminTokenProvider tokenProvider) {
        return groups -> groups.filterByName("person-service")
                .forEachClient((group, builder) -> builder.requestInterceptor((request, body, execution) -> {
                    request.getHeaders().setBearerAuth(tokenProvider.getToken());
                    return execution.execute(request, body);
                }));
    }
}
