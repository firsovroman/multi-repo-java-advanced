package com.paymentplatform.individuals.gateway;

import com.paymentplatform.individuals.error.EmailAlreadyExistsException;
import com.paymentplatform.individuals.error.ExternalServiceException;
import com.paymentplatform.individuals.error.ExternalServiceUnavailableException;
import com.paymentplatform.individuals.error.PersonNotFoundException;
import com.paymentplatform.individuals.metrics.ExternalCallMetrics;
import com.paymentplatform.person.client.api.UsersApi;
import com.paymentplatform.person.client.model.CreateUserRequest;
import com.paymentplatform.person.client.model.UserResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.UUID;
import java.util.function.Supplier;

@Component
public class PersonGateway {

    static final String SERVICE = "person-service";

    private final UsersApi usersApi;
    private final ExternalCallMetrics metrics;

    public PersonGateway(UsersApi usersApi, ExternalCallMetrics metrics) {
        this.usersApi = usersApi;
        this.metrics = metrics;
    }

    public UUID createUser(String email, String firstName, String lastName) {
        CreateUserRequest request = new CreateUserRequest(email, firstName, lastName);
        UserResponse user = call("create_user", () -> usersApi.createUser(request));
        if (user == null || user.getId() == null) {
            throw new ExternalServiceException(SERVICE, new IllegalStateException("person-service returned no user id"));
        }
        return user.getId();
    }

    public UserResponse getUserById(UUID userUid) {
        return call("get_user_by_id", () -> {
            try {
                return usersApi.getUserById(userUid);
            } catch (HttpClientErrorException.NotFound e) {
                throw new PersonNotFoundException(e);
            }
        });
    }

    private <T> T call(String operation, Supplier<T> call) {
        try {
            return metrics.record(ExternalCallMetrics.PERSON_SERVICE, operation, call);
        } catch (HttpClientErrorException.Conflict e) {
            throw new EmailAlreadyExistsException();
        } catch (ResourceAccessException e) {
            throw new ExternalServiceUnavailableException(SERVICE, e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                throw new ExternalServiceUnavailableException(SERVICE, e);
            }
            throw new ExternalServiceException(SERVICE, e);
        } catch (RestClientException e) {
            throw new ExternalServiceException(SERVICE, e);
        }
    }
}
