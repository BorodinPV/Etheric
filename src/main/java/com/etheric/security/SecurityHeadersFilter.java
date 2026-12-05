package com.etheric.security;

import com.etheric.config.EthericSecurityConfig;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.core.Context;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

/**
 * Security headers on every response of Etheric's own endpoints.
 * <p>
 * Nothing an authorization server returns may be cached or framed: the pages show session data and
 * CSRF tokens, the token endpoints return credentials, and a framed consent page can be clicked
 * for the user without them seeing it (clickjacking).
 * <p>
 * The headers are written to the response before the request is handled, and this filter runs
 * first (priority 1, the default is 5000): a request aborted by one of the other filters (rate
 * limit, admin authentication) never reaches the filters after it. Exception mappers and
 * redirects are covered as well.
 */
@ApplicationScoped
public class SecurityHeadersFilter {

    /**
     * The pages load Etheric's own styles and scripts only.
     * There is no {@code 'unsafe-inline'}: an inline {@code <style>}, {@code <script>} or
     * {@code on*} handler added to a template is blocked by the browser. Templates are checked
     * for that in {@code TemplatesContentSecurityPolicyTest}.
     * <p>
     * There is no {@code form-action} on purpose. The browser checks that directive on the
     * redirect that follows a form submission, and two forms end with a redirect to another
     * origin: consent (approve or deny) and registration with a {@code return_uri}. With
     * {@code form-action 'self'} the browser blocks that redirect and the user stays on a page
     * whose request is already consumed.
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'";

    @Context
    HttpServerRequest request;

    private final EthericSecurityConfig securityConfig;

    public SecurityHeadersFilter(EthericSecurityConfig securityConfig) {
        this.securityConfig = securityConfig;
    }

    @ServerRequestFilter(preMatching = true, priority = 1)
    public void setSecurityHeaders() {
        HttpServerResponse response = request.response();
        response.putHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        response.putHeader("X-Frame-Options", "DENY");
        response.putHeader("X-Content-Type-Options", "nosniff");
        // same-origin, not no-referrer: after a language switch the admin console returns the user to
        // the page they were on, falling back to Referer. Other origins get no Referer, so the
        // authorization state never leaves Etheric that way.
        response.putHeader("Referrer-Policy", "same-origin");
        response.putHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        response.putHeader("Cache-Control", "no-store");
        response.putHeader("Pragma", "no-cache");
        if (securityConfig.hstsMaxAgeSeconds() > 0 && request.isSSL()) {
            response.putHeader("Strict-Transport-Security", "max-age=" + securityConfig.hstsMaxAgeSeconds());
        }
    }
}
