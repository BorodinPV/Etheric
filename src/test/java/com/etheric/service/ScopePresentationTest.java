package com.etheric.service;

import com.etheric.model.ConsentScope;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScopePresentationTest {

    private final ScopePresentation presentation = new ScopePresentation();

    @Test
    void knownScopes_explainedInRequestOrder() {
        List<ConsentScope> scopes = presentation.describe(List.of("email", "openid", "profile"));

        assertEquals(List.of("email", "openid", "profile"),
                scopes.stream().map(ConsentScope::name).toList());
        assertEquals(List.of("Электронная почта", "Подтверждение входа", "Имя пользователя"),
                scopes.stream().map(ConsentScope::title).toList());
        for (ConsentScope scope : scopes) {
            assertNotEquals(scope.name(), scope.title());
            assertFalse(scope.explanation().isBlank());
            assertFalse(scope.icon().isBlank());
        }
    }

    @Test
    void unknownScope_keepsRawNameAndIsNotDescribedOnTheClientsBehalf() {
        ConsentScope scope = presentation.describe(List.of("documents:read")).get(0);

        // Same title and name: the page shows the raw scope once and no separate technical label.
        assertEquals("documents:read", scope.name());
        assertEquals(scope.name(), scope.title());
        assertFalse(scope.explanation().isBlank());
    }

    @Test
    void noScopes_givesEmptyList() {
        assertTrue(presentation.describe(List.of()).isEmpty());
        assertTrue(presentation.describe(null).isEmpty());
    }
}
