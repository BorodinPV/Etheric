package com.etheric.security;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.nullValue;

/**
 * {@code Strict-Transport-Security} follows the scheme the request arrived with. Behind a trusted
 * proxy ({@code quarkus.http.proxy.proxy-address-forwarding=true}) TLS terminates at the proxy, so
 * the scheme comes from {@code X-Forwarded-Proto}.
 */
@QuarkusTest
@TestProfile(SecurityHeadersBehindProxyTest.Profile.class)
class SecurityHeadersBehindProxyTest {

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkus.http.proxy.proxy-address-forwarding", "true",
                    "etheric.security.hsts-max-age-seconds", "31536000"
            );
        }
    }

    @Test
    void httpsRequestBehindProxy_getsHsts() {
        given()
            .header("X-Forwarded-Proto", "https")
            .when()
            .get("/login")
        .then()
            .statusCode(200)
            .header("Strict-Transport-Security", "max-age=31536000");
    }

    @Test
    void plainHttpRequestBehindProxy_getsNoHsts() {
        given()
            .header("X-Forwarded-Proto", "http")
            .when()
            .get("/login")
        .then()
            .statusCode(200)
            .header("Strict-Transport-Security", nullValue());
    }
}
