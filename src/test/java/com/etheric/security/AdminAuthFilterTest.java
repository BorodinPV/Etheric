package com.etheric.security;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@QuarkusTest
class AdminAuthFilterTest {

    private static final String ADMIN_KEY = "test-admin-key";

    @Test
    void jsonApi_withoutApiKey_returnsUnauthorizedJson() {
        given()
        .when()
            .get("/admin/clients")
        .then()
            .statusCode(401)
            .contentType(ContentType.JSON)
            .body("error", equalTo("unauthorized"));
    }

    @Test
    void jsonApi_withValidApiKey_returnsOk() {
        given()
            .header("X-Admin-Api-Key", ADMIN_KEY)
        .when()
            .get("/admin/clients")
        .then()
            .statusCode(200)
            .body("client_id", hasItem("test-client"));
    }

    @Test
    void console_withoutSession_redirectsToLogin() {
        given()
            .redirects().follow(false)
        .when()
            .get("/admin/console/users")
        .then()
            .statusCode(303)
            .header("Location", allOf(
                    containsString("/admin/console/login"),
                    containsString("redirect_uri=")));
    }

    @Test
    void consoleLogin_isPublic() {
        given()
        .when()
            .get("/admin/console/login")
        .then()
            .statusCode(200)
            .body(containsString("Sign in"));
    }

    @Test
    void adminCss_isPublic() {
        given()
        .when()
            .get("/admin/admin-console.css")
        .then()
            .statusCode(200)
            .body(containsString("--sidebar-width"));
    }

    @Test
    void console_doesNotAcceptApiKeyInsteadOfCookie() {
        given()
            .header("X-Admin-Api-Key", ADMIN_KEY)
            .redirects().follow(false)
        .when()
            .get("/admin/console/clients")
        .then()
            .statusCode(303)
            .header("Location", containsString("/admin/console/login"));
    }

    @Test
    void jsonApi_stillRequiresApiKeyWhenCookiePresent() {
        given()
            .contentType(ContentType.JSON)
            .cookie("ADMIN_SESSION", "fake-session")
            .body(Map.of("client_name", "App", "redirect_uris", List.of("http://localhost/cb")))
        .when()
            .post("/admin/clients")
        .then()
            .statusCode(401);
    }

    @Test
    void console_sessionEndsWhenAdminRoleIsRevoked() {
        String sessionId = loginAsAdmin();
        UUID adminId = UUID.fromString("b0000000-0000-0000-0000-000000000002");
        try {
            // Valid while the user is still an admin.
            given()
                .cookie("ADMIN_SESSION", sessionId)
            .when()
                .get("/admin/console/clients")
            .then()
                .statusCode(200);

            given()
                .header("X-Admin-Api-Key", ADMIN_KEY)
                .contentType(ContentType.JSON)
                .body(Map.of("roles", List.of("user")))
            .when()
                .put("/admin/users/" + adminId)
            .then()
                .statusCode(200);

            // Effective at once, not when the session expires.
            given()
                .cookie("ADMIN_SESSION", sessionId)
                .redirects().follow(false)
            .when()
                .get("/admin/console/clients")
            .then()
                .statusCode(303)
                .header("Location", containsString("/admin/console/login"));
        } finally {
            given()
                .header("X-Admin-Api-Key", ADMIN_KEY)
                .contentType(ContentType.JSON)
                .body(Map.of("roles", List.of("admin", "user")))
            .when()
                .put("/admin/users/" + adminId)
            .then()
                .statusCode(200);
        }
    }

    @Test
    void console_sessionEndsWhenAdminIsDisabled() {
        String sessionId = loginAsAdmin();
        UUID adminId = UUID.fromString("b0000000-0000-0000-0000-000000000002");
        try {
            given()
                .header("X-Admin-Api-Key", ADMIN_KEY)
                .contentType(ContentType.JSON)
                .body(Map.of("enabled", false))
            .when()
                .put("/admin/users/" + adminId)
            .then()
                .statusCode(200);

            given()
                .cookie("ADMIN_SESSION", sessionId)
                .redirects().follow(false)
            .when()
                .get("/admin/console/clients")
            .then()
                .statusCode(303)
                .header("Location", containsString("/admin/console/login"));
        } finally {
            given()
                .header("X-Admin-Api-Key", ADMIN_KEY)
                .contentType(ContentType.JSON)
                .body(Map.of("enabled", true))
            .when()
                .put("/admin/users/" + adminId)
            .then()
                .statusCode(200);
        }
    }

    @Test
    void unknownRoute_returns404Not500() {
        given()
        .when()
            .get("/no-such-route")
        .then()
            .statusCode(404)
            .body("error", equalTo("not_found"));
    }

    private String loginAsAdmin() {
        io.restassured.response.Response loginPage = given().get("/admin/console/login");
        String anonymousSession = extractCookie(loginPage.getHeader("Set-Cookie"));
        int marker = loginPage.body().asString().indexOf("name=\"csrf_token\"");
        String body = loginPage.body().asString();
        int valueStart = body.indexOf("value=\"", marker) + "value=\"".length();
        String csrf = body.substring(valueStart, body.indexOf('"', valueStart));

        io.restassured.response.Response response = given()
            .contentType(ContentType.URLENC)
            .cookie("ADMIN_SESSION", anonymousSession)
            .formParam("username", "admin")
            .formParam("password", "admin")
            .formParam("csrf_token", csrf)
            .redirects().follow(false)
        .when()
            .post("/admin/console/login");

        response.then().statusCode(303).header("Set-Cookie", containsString("ADMIN_SESSION="));
        return extractCookie(response.getHeader("Set-Cookie"));
    }

    private static String extractCookie(String setCookie) {
        int start = setCookie.indexOf("ADMIN_SESSION=");
        org.junit.jupiter.api.Assertions.assertTrue(start >= 0);
        int valueStart = start + "ADMIN_SESSION=".length();
        int end = setCookie.indexOf(';', valueStart);
        return end >= 0 ? setCookie.substring(valueStart, end) : setCookie.substring(valueStart);
    }
}
