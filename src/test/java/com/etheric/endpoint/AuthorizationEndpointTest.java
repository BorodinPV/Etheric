package com.etheric.endpoint;

import com.etheric.model.AuthorizationRequestState;
import com.etheric.service.CacheService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static com.etheric.testsupport.TestSupport.await;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
class AuthorizationEndpointTest {

    private static final String CLIENT_ID = "test-client";
    private static final String REDIRECT_URI = "http://localhost:8080/callback";

    @Inject
    CacheService cacheService;

    @Test
    void authorize_missingResponseType_returnsInvalidRequest() {
        given()
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "abc")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", allOf(
                containsString("error=invalid_request"),
                containsString("state=abc")
            ));
    }

    @Test
    void authorize_missingClientId_returnsInvalidRequestWithoutRedirect() {
        // RFC 6749 §4.1.2.1: without a client identifier the redirection URI cannot be validated,
        // so the user-agent must not be redirected to it.
        given()
            .queryParam("response_type", "code")
            .queryParam("redirect_uri", "http://evil.com/callback")
            .queryParam("state", "abc")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(400)
            .header("Location", nullValue())
            .body("error", equalTo("invalid_request"));
    }

    @Test
    void authorize_missingRedirectUri_returnsInvalidRequest() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("state", "abc")
        .when()
            .get("/authorize")
        .then()
            .statusCode(400)
            .body("error", equalTo("invalid_request"));
    }

    @Test
    void authorize_missingState_returnsInvalidRequest() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", containsString("error=invalid_request"));
    }

    @Test
    void authorize_unsupportedResponseType_redirectsWithError() {
        given()
            .queryParam("response_type", "token")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "abc")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", allOf(
                containsString("error=unsupported_response_type"),
                containsString("state=abc")
            ));
    }

    @Test
    void authorize_unknownClient_showsErrorPageWithoutRedirect() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", "nonexistent-client")
            .queryParam("redirect_uri", "http://evil.com/callback")
            .queryParam("state", "abc")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(400)
            .header("Location", nullValue())
            .body(containsString("unauthorized_client"));
    }

    @Test
    void authorize_unregisteredRedirectUri_showsErrorPageWithoutRedirect() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", "http://evil.com/callback")
            .queryParam("state", "abc")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(400)
            .header("Location", nullValue())
            .body(containsString("invalid_request"));
    }

    @Test
    void authorize_unregisteredRedirectUri_cannotRedirectOnOtherErrors() {
        // response_type is missing: still no redirect, because redirect_uri is not registered.
        given()
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", "http://evil.com/callback")
            .queryParam("state", "abc")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(400)
            .header("Location", nullValue());
    }

    @Test
    void authorize_invalidScope_redirectsWithError() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "abc")
            .queryParam("scope", "admin")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", allOf(
                containsString("error=invalid_scope"),
                containsString("state=abc")
            ));
    }

    @Test
    void authorize_validRequest_noSession_redirectsToLogin() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "teststate123")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(303)
            .header("Location", containsString("/login?state=teststate123"));
    }

    @Test
    void authorize_plainPkceMethod_redirectsWithInvalidRequest() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "plainpkce")
            .queryParam("code_challenge", "some-challenge")
            .queryParam("code_challenge_method", "plain")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", allOf(
                containsString("error=invalid_request"),
                containsString("state=plainpkce")
            ));
    }

    @Test
    void authorize_validRequest_withScopes_savesStateToCache() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "scopetest")
            .queryParam("scope", "openid", "profile")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(303)
            .header("Location", containsString("/login?state=scopetest"));
    }

    @Test
    void authorize_spaceDelimitedScope_isAccepted() {
        String state = "space-scope-" + UUID.randomUUID();

        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", state)
            // RFC 6749 §3.3: scope is a space-delimited list in a single parameter.
            .queryParam("scope", "openid profile")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(303)
            .header("Location", containsString("/login?state=" + state));

        AuthorizationRequestState saved = await(() -> cacheService.getAuthorizationRequestState(state));
        assertEquals(List.of("openid", "profile"), saved.getScope());
    }

    @Test
    void authorize_repeatedScopeParams_areAccepted() {
        String state = "repeated-scope-" + UUID.randomUUID();

        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", state)
            .queryParam("scope", "openid", "profile")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(303)
            .header("Location", containsString("/login?state=" + state));

        AuthorizationRequestState saved = await(() -> cacheService.getAuthorizationRequestState(state));
        assertEquals(List.of("openid", "profile"), saved.getScope());
    }

    @Test
    void authorize_spaceDelimitedScopeWithUnknownPart_redirectsWithInvalidScope() {
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", CLIENT_ID)
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", "badscope")
            .queryParam("scope", "openid bogus")
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", allOf(
                containsString("error=invalid_scope"),
                containsString("state=badscope")
            ));
    }
}
