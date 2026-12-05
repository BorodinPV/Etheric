package com.etheric.service;

import com.etheric.model.UserCreateRequest;
import com.etheric.repository.ClientRepository;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.RequiredArgsConstructor;

import java.util.List;

@ApplicationScoped
@RequiredArgsConstructor
public class RegistrationService {

    private final AdminUserService adminUserService;
    private final ClientRepository clientRepository;

    /**
     * Creates the account with the default {@code user} role and no client memberships:
     * membership is granted by an administrator only. A self-registered user can sign in to
     * clients with {@code require_membership=false}; for the others an admin must assign them.
     */
    public Uni<RegistrationResult> register(String username, String password, String email) {
        UserCreateRequest request = new UserCreateRequest(
                username, password, blankToNull(email), List.of("user"), true);
        return adminUserService.create(request).map(result -> {
            if (!result.isSuccess()) {
                return RegistrationResult.failure(translateCreateError(result));
            }
            return RegistrationResult.success(result.value().getId().toString());
        });
    }

    public Uni<Boolean> isReturnUriAllowed(String clientId, String returnUri) {
        if (clientId == null || clientId.isBlank() || returnUri == null || returnUri.isBlank()) {
            return Uni.createFrom().item(false);
        }
        return clientRepository.isRedirectUriValid(clientId.trim(), returnUri.trim());
    }

    private static String translateCreateError(AdminServiceResult<?> result) {
        String description = result.errorDescription();
        if ("username already exists".equals(description)) {
            return "Имя пользователя уже занято";
        }
        if (description != null && description.startsWith("password must be at least")) {
            return "Пароль должен быть не короче " + AdminUserService.MIN_PASSWORD_LENGTH + " символов";
        }
        if ("username and password are required".equals(description)) {
            return "Укажите имя пользователя и пароль";
        }
        return description != null ? description : "Не удалось зарегистрироваться";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record RegistrationResult(boolean success, String userId, String errorMessage) {
        static RegistrationResult success(String userId) {
            return new RegistrationResult(true, userId, null);
        }

        static RegistrationResult failure(String errorMessage) {
            return new RegistrationResult(false, null, errorMessage);
        }
    }
}
