package com.etheric.security;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/**
 * Every response of Etheric's endpoints carries the security headers, whatever produced it:
 * a page, a token endpoint, a request aborted by another filter, an error or a redirect.
 */
@QuarkusTest
class SecurityHeadersTest {

    private static final String AUTHORIZE_URL =
            "/authorize?response_type=code&client_id=test-client"
                    + "&redirect_uri=http://localhost:8080/callback&state=security-headers-test"
                    + "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
                    + "&code_challenge_method=S256";

    @Test
    void htmlPage_isNotCachedNotFramedAndRestrictedByCsp() {
        given()
            .when()
            .get("/login")
        .then()
            .statusCode(200)
            .header("Cache-Control", "no-store")
            .header("Pragma", "no-cache")
            .header("X-Frame-Options", "DENY")
            .header("X-Content-Type-Options", "nosniff")
            .header("Referrer-Policy", "same-origin")
            .header("Content-Security-Policy", SecurityHeadersFilter.CONTENT_SECURITY_POLICY);
    }

    @Test
    void tokenResponse_isNotCached() {
        given()
            .contentType(ContentType.URLENC)
            .formParam("grant_type", "authorization_code")
            .formParam("code", "unknown-code")
            .when()
            .post("/token")
        .then()
            .statusCode(Matchers.lessThan(500))
            .header("Cache-Control", "no-store")
            .header("Pragma", "no-cache");
    }

    @Test
    void responsesThatNeverReachAResourceMethod_areCoveredToo() {
        // Aborted by AdminAuthFilter: no API key.
        given()
            .when()
            .get("/admin/clients")
        .then()
            .statusCode(401)
            .header("Cache-Control", "no-store")
            .header("X-Frame-Options", "DENY");

        // Unknown route, written by GlobalExceptionMapper.
        given()
            .when()
            .get("/no-such-route")
        .then()
            .statusCode(404)
            .header("Cache-Control", "no-store")
            .header("X-Frame-Options", "DENY");

        // Redirect to the login page.
        given()
            .redirects().follow(false)
            .when()
            .get(AUTHORIZE_URL)
        .then()
            .statusCode(303)
            .header("Cache-Control", "no-store")
            .header("X-Frame-Options", "DENY");
    }

    @Test
    void hsts_isNotSentOverPlainHttp() {
        given()
            .when()
            .get("/login")
        .then()
            .header("Strict-Transport-Security", nullValue());
    }

    @Test
    void stylesheetsMovedOutOfTheTemplates_areServed() {
        given()
            .when()
            .get("/css/auth.css")
        .then()
            .statusCode(200)
            .header("Content-Type", containsString("text/css"));
        given()
            .when()
            .get("/css/consent.css")
        .then()
            .statusCode(200);
        given()
            .when()
            .get("/css/error.css")
        .then()
            .statusCode(200);
    }
}
