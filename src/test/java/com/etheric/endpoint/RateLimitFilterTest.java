package com.etheric.endpoint;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

@QuarkusTest
@TestProfile(RateLimitTestProfile.class)
class RateLimitFilterTest {

    private static final String AUTHORIZE_URL =
            "/authorize?response_type=code&client_id=test-client"
                    + "&redirect_uri=http://localhost:8080/callback&state=rate-limit-test";
    private static final int LIMIT = 2;

    @Test
    void authorize_exceedsRateLimit_returns429() throws InterruptedException {
        startOfFreshWindow();

        authorize(null).statusCode(303);
        authorize(null).statusCode(303);

        authorize(null)
            .statusCode(429)
            .body("error", equalTo("temporarily_unavailable"));
    }

    @Test
    void authorize_forgedForwardedForHeader_doesNotBypassLimit() throws InterruptedException {
        startOfFreshWindow();

        // Each request claims a different client IP; the bucket still follows the real connection.
        authorize("203.0.113.1").statusCode(303);
        authorize("203.0.113.2").statusCode(303);

        authorize("203.0.113.3")
            .statusCode(429)
            .body("error", equalTo("temporarily_unavailable"));
    }

    private io.restassured.response.ValidatableResponse authorize(String forwardedFor) {
        var request = given().redirects().follow(false);
        if (forwardedFor != null) {
            request = request.header("X-Forwarded-For", forwardedFor);
        }
        return request.when().get(AUTHORIZE_URL).then();
    }

    /** Waits for the next two-second window so the counter starts from zero. */
    private static void startOfFreshWindow() throws InterruptedException {
        long millisIntoWindow = System.currentTimeMillis() % 2000;
        Thread.sleep(2000 - millisIntoWindow + 50);
    }
}
