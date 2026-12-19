package com.paymentplatform.individuals.unit;

import com.paymentplatform.individuals.error.EmailAlreadyExistsException;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.ExternalServiceUnavailableException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.gateway.PersonGateway;
import com.paymentplatform.individuals.metrics.ExternalCallMetrics;
import com.paymentplatform.person.client.api.UsersApi;
import com.paymentplatform.person.client.model.CreateUserRequest;
import com.paymentplatform.person.client.model.UserResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PersonGatewayTest {

    @Mock
    private UsersApi usersApi;

    private SimpleMeterRegistry meterRegistry;
    private PersonGateway gateway;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        gateway = new PersonGateway(usersApi, new ExternalCallMetrics(meterRegistry));
    }

    @Test
    void createUserReturnsUserUidAndRecordsTimer() {
        UUID userUid = UUID.randomUUID();
        CreateUserRequest expected = new CreateUserRequest("user@example.com", "Ivan", "Ivanov");
        when(usersApi.createUser(expected)).thenReturn(user(userUid));

        UUID result = gateway.createUser("user@example.com", "Ivan", "Ivanov");

        assertThat(result).isEqualTo(userUid);
        assertThat(meterRegistry.get(ExternalCallMetrics.PERSON_SERVICE)
                .tag("operation", "create_user").tag("outcome", "success").timer().count()).isEqualTo(1);
    }

    @Test
    void getUserByIdReturnsUserAndRecordsTimer() {
        UUID userUid = UUID.randomUUID();
        UserResponse user = user(userUid);
        when(usersApi.getUserById(userUid)).thenReturn(user);

        assertThat(gateway.getUserById(userUid)).isSameAs(user);
        assertThat(meterRegistry.get(ExternalCallMetrics.PERSON_SERVICE)
                .tag("operation", "get_user_by_id").tag("outcome", "success").timer().count()).isEqualTo(1);
    }

    @Test
    void missingUserIsTranslatedToInternalError() {
        UUID userUid = UUID.randomUUID();
        when(usersApi.getUserById(userUid)).thenThrow(responseError(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> gateway.getUserById(userUid))
                .isInstanceOfSatisfying(PersonNotFoundException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR));
    }

    @Test
    void conflictIsTranslatedToEmailAlreadyExists() {
        when(usersApi.createUser(any())).thenThrow(responseError(HttpStatus.CONFLICT));

        assertThatThrownBy(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov"))
                .isInstanceOf(EmailAlreadyExistsException.class);
        assertThat(meterRegistry.get(ExternalCallMetrics.PERSON_SERVICE).tag("outcome", "error").timer().count())
                .isEqualTo(1);
    }

    @Test
    void networkErrorIsTranslatedToUnavailable() {
        when(usersApi.createUser(any())).thenThrow(new ResourceAccessException("Connection refused"));

        assertThatThrownBy(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov"))
                .isInstanceOf(ExternalServiceUnavailableException.class);
    }

    @Test
    void serverErrorIsTranslatedToUnavailable() {
        when(usersApi.createUser(any())).thenThrow(responseError(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov"))
                .isInstanceOf(ExternalServiceUnavailableException.class);
    }

    @Test
    void unexpectedClientErrorIsTranslatedToExternalServiceError() {
        when(usersApi.createUser(any())).thenThrow(responseError(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void responseWithoutUserUidIsExternalServiceError() {
        when(usersApi.createUser(any())).thenReturn(new UserResponse());

        assertThatThrownBy(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov"))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void malformedResponseBodyIsExternalServiceError() {
        when(usersApi.createUser(any())).thenThrow(new RestClientException("JSON decoding error"));

        assertThatThrownBy(() -> gateway.createUser("user@example.com", "Ivan", "Ivanov"))
                .isInstanceOf(ExternalServiceException.class);
    }

    private static UserResponse user(UUID userUid) {
        OffsetDateTime now = OffsetDateTime.now();
        return new UserResponse(userUid, "user@example.com", "Ivan", "Ivanov", false, now, now);
    }

    private static HttpClientErrorException responseError(HttpStatus status) {
        return HttpClientErrorException.create(status, status.getReasonPhrase(), HttpHeaders.EMPTY,
                new byte[0], StandardCharsets.UTF_8);
    }
}
