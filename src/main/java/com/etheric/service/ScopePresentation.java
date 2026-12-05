package com.etheric.service;

import com.etheric.model.ConsentScope;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Human-readable form of the scopes requested on the consent screen ({@code GET /consent}).
 * <p>Only the standard OIDC scopes have a meaning Etheric knows. Any other scope is defined by the
 * client itself, so it is shown under its raw name and never described on the client's behalf.
 */
@ApplicationScoped
public class ScopePresentation {

    private static final Map<String, ConsentScope> KNOWN = Map.of(
            "openid", new ConsentScope("openid", "Подтверждение входа",
                    "Приложение получит подтверждение, что вы вошли, и уникальный код вашего аккаунта.", "signin"),
            "profile", new ConsentScope("profile", "Имя пользователя",
                    "Ваш логин в Etheric.", "user"),
            "email", new ConsentScope("email", "Электронная почта",
                    "Адрес почты, указанный в вашем аккаунте.", "mail"));

    public List<ConsentScope> describe(Collection<String> scopes) {
        if (scopes == null) {
            return List.of();
        }
        return scopes.stream().map(ScopePresentation::describeOne).toList();
    }

    private static ConsentScope describeOne(String scope) {
        ConsentScope known = KNOWN.get(scope);
        return known != null ? known
                : new ConsentScope(scope, scope,
                        "Что даёт это разрешение, решает само приложение — Etheric этого не знает. "
                                + "Если сомневаетесь, отклоните запрос.", "key");
    }
}
