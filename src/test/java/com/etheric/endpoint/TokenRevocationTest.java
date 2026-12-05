package com.etheric.endpoint;

import com.etheric.entity.User;
import com.etheric.model.AuthorizationCodeData;
import com.etheric.model.RefreshTokenData;
import com.etheric.model.SessionData;
import com.etheric.repository.UserRepository;
import com.etheric.service.CacheService;
import com.etheric.service.UserClientMembershipService;
import com.etheric.util.PkceUtil;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.http.Cookie;
import io.restassured.response.Response;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.etheric.testsupport.TestSupport.await;
import static com.etheric.testsupport.TestSupport.awaitVoid;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Disabling a user or resetting a password must end the user's access right away, and a client's
 * membership rule must hold on refresh as well as on authorize.
 */
@QuarkusTest
class TokenRevocationTest {

    private static final String ADMIN_KEY = "test-admin-key";
    private static final String TEST_USER_ID = "b0000000-0000-0000-0000-000000000001";
    private static final String REDIRECT_URI = "http://localhost:8080/callback";
    private static final String VERIFIER = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG";

    @Inject
    CacheService cacheService;

    @Inject
    UserRepository userRepository;

    @Inject
    UserClientMembershipService membershipService;

    @Test
    void refresh_disabledUser_isRejected() {
        UUID userId = createUser();
        String refreshToken = saveRefreshToken(userId, "test-client", "openid");
        // Disabled straight in the database: no revocation marker exists, so only the enabled check protects here.
        setEnabledDirectly(userId, false);

        refresh(refreshToken, "test-client", null)
            .statusCode(400)
            .body("error", equalTo("invalid_grant"));
    }

    @Test
    void authCode_disabledUser_isRejected() {
        UUID userId = createUser();
        setEnabledDirectly(userId, false);
        String code = saveAuthorizationCode(userId);

        redeemCode(code)
            .statusCode(400)
            .body("error", equalTo("invalid_grant"));
    }

    @Test
    void authorize_withSessionOfDisabledUser_isDenied() {
        UUID userId = createUser();
        String sessionId = UUID.randomUUID().toString();
        awaitVoid(cacheService.saveSession(sessionId,
                new SessionData(userId.toString(), null, System.currentTimeMillis()), 1800));
        setEnabledDirectly(userId, false);

        String state = UUID.randomUUID().toString();
        given()
            .queryParam("response_type", "code")
            .queryParam("client_id", "test-client")
            .queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("state", state)
            .cookie(new Cookie.Builder("SESSIONID", sessionId).build())
            .redirects().follow(false)
        .when()
            .get("/authorize")
        .then()
            .statusCode(302)
            .header("Location", allOf(
                    containsString("error=access_denied"),
                    containsString("state=" + state)));
    }

    @Test
    void refresh_tokenRevokedForUser_isRejectedWhileNewerTokensStillWork() throws InterruptedException {
        UUID userId = createUser();
        String oldRefreshToken = saveRefreshToken(userId, "test-client", "openid");
        awaitVoid(() -> cacheService.revokeUserTokens(userId.toString()));

        refresh(oldRefreshToken, "test-client", null)
            .statusCode(400)
            .body("error", equalTo("invalid_grant"));

        // issued_at has millisecond precision: make sure the next token is strictly newer.
        Thread.sleep(5);
        String newRefreshToken = saveRefreshToken(userId, "test-client", "openid");

        refresh(newRefreshToken, "test-client", null)
            .statusCode(200)
            .body("access_token", notNullValue());
    }

    @Test
    void disablingUser_viaAdminApi_endsSessionsAndTokens() throws InterruptedException {
        UUID userId = createUser();
        String sessionId = UUID.randomUUID().toString();
        awaitVoid(cacheService.saveSession(sessionId,
                new SessionData(userId.toString(), null, System.currentTimeMillis()), 1800));
        String refreshToken = saveRefreshToken(userId, "test-client", "openid");
        Thread.sleep(5);

        given()
            .header("X-Admin-Api-Key", ADMIN_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("enabled", false))
        .when()
            .put("/admin/users/" + userId)
        .then()
            .statusCode(200)
            .body("enabled", equalTo(false));

        assertNull(await(cacheService.getSession(sessionId)));
        // Anything issued before the disable call (here: a minute ago) is covered by the revocation.
        assertTrue(await(() -> cacheService.isRevokedForUser(userId.toString(), System.currentTimeMillis() - 60_000)));
        refresh(refreshToken, "test-client", null)
            .statusCode(400)
            .body("error", equalTo("invalid_grant"));
    }

    @Test
    void passwordChange_viaAdminApi_revokesTokens() throws InterruptedException {
        UUID userId = createUser();
        String refreshToken = saveRefreshToken(userId, "test-client", "openid");
        Thread.sleep(5);

        given()
            .header("X-Admin-Api-Key", ADMIN_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("new_password", "another-password-123"))
        .when()
            .put("/admin/users/" + userId + "/password")
        .then()
            .statusCode(204);

        refresh(refreshToken, "test-client", null)
            .statusCode(400)
            .body("error", equalTo("invalid_grant"));
    }

    @Test
    void refresh_withoutMembership_isRejectedUntilMembershipIsGranted() {
        // Clients registered through the Admin API require membership by default.
        Response response = given()
            .header("X-Admin-Api-Key", ADMIN_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of(
                    "client_name", "Revocation Membership Client",
                    "redirect_uris", List.of(REDIRECT_URI)))
        .when()
            .post("/admin/clients");
        response.then().statusCode(201);
        String clientId = response.jsonPath().getString("client_id");
        String clientSecret = response.jsonPath().getString("client_secret");

        String refreshToken = saveRefreshToken(UUID.fromString(TEST_USER_ID), clientId, "openid");

        refresh(refreshToken, clientId, clientSecret)
            .statusCode(400)
            .body("error", equalTo("invalid_grant"));

        awaitVoid(() -> membershipService.ensureMembership(UUID.fromString(TEST_USER_ID), clientId));
        String memberRefreshToken = saveRefreshToken(UUID.fromString(TEST_USER_ID), clientId, "openid");

        refresh(memberRefreshToken, clientId, clientSecret)
            .statusCode(200)
            .body("access_token", notNullValue());
    }

    private UUID createUser() {
        Response response = given()
            .header("X-Admin-Api-Key", ADMIN_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("username", "revocation-" + UUID.randomUUID(), "password", "password123"))
        .when()
            .post("/admin/users");
        response.then().statusCode(201);
        return UUID.fromString(response.jsonPath().getString("id"));
    }

    private String saveRefreshToken(UUID userId, String clientId, String scope) {
        String refreshToken = "revocation-refresh-" + UUID.randomUUID();
        awaitVoid(cacheService.saveRefreshToken(refreshToken,
                new RefreshTokenData(userId.toString(), clientId, List.of(scope)), 604800));
        return refreshToken;
    }

    private String saveAuthorizationCode(UUID userId) {
        String code = UUID.randomUUID().toString();
        awaitVoid(cacheService.saveAuthorizationCode(code, new AuthorizationCodeData(
                "test-client", userId.toString(), REDIRECT_URI, List.of("openid"),
                PkceUtil.s256Challenge(VERIFIER), "S256", null), 600));
        return code;
    }

    private ValidatableResponse refresh(String refreshToken, String clientId, String clientSecret) {
        var request = given()
                .contentType(ContentType.URLENC)
                .formParam("grant_type", "refresh_token")
                .formParam("refresh_token", refreshToken)
                .formParam("client_id", clientId);
        if (clientSecret != null) {
            request = request.formParam("client_secret", clientSecret);
        }
        return request.when().post("/token").then();
    }

    private ValidatableResponse redeemCode(String code) {
        return given()
                .contentType(ContentType.URLENC)
                .formParam("grant_type", "authorization_code")
                .formParam("code", code)
                .formParam("redirect_uri", REDIRECT_URI)
                .formParam("client_id", "test-client")
                .formParam("code_verifier", VERIFIER)
            .when()
                .post("/token")
            .then();
    }

    private void setEnabledDirectly(UUID userId, boolean enabled) {
        User user = await(() -> userRepository.findUserById(userId)).orElseThrow();
        user.enabled = enabled;
        awaitVoid(() -> userRepository.updateUser(user));
    }
}
