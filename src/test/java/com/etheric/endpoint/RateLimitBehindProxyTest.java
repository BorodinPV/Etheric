package com.etheric.endpoint;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/**
 * Behind a trusted reverse proxy ({@code quarkus.http.proxy.proxy-address-forwarding=true}) the
 * forwarded client address selects the bucket; {@code X-Forwarded-For} is never read on its own.
 */
@QuarkusTest
@TestProfile(RateLimitBehindProxyTest.Profile.class)
class RateLimitBehindProxyTest {

    private static final String AUTHORIZE_URL =
            "/authorize?response_type=code&client_id=test-client"
                    + "&redirect_uri=http://localhost:8080/callback&state=rate-limit-proxy-test";

    private static final String CLIENT_A = "203.0.113.10";
    private static final String CLIENT_B = "198.51.100.20";

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "etheric.rate-limit.enabled", "true",
                    "etheric.rate-limit.window-seconds", "2",
                    "etheric.rate-limit.authorize-max", "1",
                    "etheric.rate-limit.login-max", "1000",
                    "etheric.rate-limit.token-max", "1000",
                    "etheric.rate-limit.consent-max", "1000",
                    "quarkus.http.proxy.proxy-address-forwarding", "true"
            );
        }
    }

    @Test
    void forwardedClientAddress_selectsBucketBehindProxy() throws InterruptedException {
        long millisIntoWindow = System.currentTimeMillis() % 2000;
        Thread.sleep(2000 - millisIntoWindow + 50);

        authorizeAs(CLIENT_A).statusCode(303);
        // A different forwarded client has a bucket of its own.
        authorizeAs(CLIENT_B).statusCode(303);

        authorizeAs(CLIENT_A).statusCode(429).body("error", equalTo("temporarily_unavailable"));
        authorizeAs(CLIENT_B).statusCode(429).body("error", equalTo("temporarily_unavailable"));
    }

    private io.restassured.response.ValidatableResponse authorizeAs(String forwardedFor) {
        return given()
                .header("X-Forwarded-For", forwardedFor)
                .redirects().follow(false)
            .when()
                .get(AUTHORIZE_URL)
            .then();
    }
}
