package com.etheric.service;

import com.etheric.model.IntrospectionResponse;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.RequiredArgsConstructor;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * RFC 7662 token introspection logic used by {@code POST /introspect}.
 * <p>
 * Redis is the source of truth: a token is active only while its entry exists there, has not
 * expired and has not been revoked with its user's tokens. A JWT with a valid signature is not
 * enough, so revoked tokens, forged tokens and ID tokens all introspect as inactive.
 */
@ApplicationScoped
@RequiredArgsConstructor
public class TokenIntrospectionService {

    private final CacheService cacheService;
    private final JwtService jwtService;

    public Uni<IntrospectionResponse> introspect(String token, String tokenTypeHint) {
        if (token == null || token.isBlank()) {
            return Uni.createFrom().item(inactive());
        }
        if ("refresh_token".equals(tokenTypeHint)) {
            return lookupRefreshToken(token).flatMap(response ->
                    response.isActive() ? Uni.createFrom().item(response) : lookupAccessToken(token));
        }
        return lookupAccessToken(token).flatMap(response -> {
            if (response.isActive() || "access_token".equals(tokenTypeHint)) {
                return Uni.createFrom().item(response);
            }
            return lookupRefreshToken(token);
        });
    }

    private Uni<IntrospectionResponse> lookupAccessToken(String token) {
        return cacheService.getAccessToken(token).flatMap(data -> {
            if (data == null || data.getExpiresAt() * 1000 < System.currentTimeMillis()) {
                return Uni.createFrom().item(inactive());
            }
            return cacheService.isRevokedForUser(data.getUserId(), data.getIssuedAt()).flatMap(revoked -> {
                if (Boolean.TRUE.equals(revoked)) {
                    return Uni.createFrom().item(inactive());
                }
                return Uni.createFrom().item(IntrospectionResponse.builder()
                        .active(true)
                        .scope(String.join(" ", data.getScopes()))
                        .clientId(data.getClientId())
                        .sub(data.getUserId())
                        .tokenType("Bearer")
                        .exp(data.getExpiresAt())
                        .iss(jwtService.getIssuer())
                        .aud(data.getClientId())
                        .build());
            });
        });
    }

    private Uni<IntrospectionResponse> lookupRefreshToken(String token) {
        return cacheService.getRefreshToken(token).flatMap(data -> {
            if (data == null) {
                return Uni.createFrom().item(inactive());
            }
            // The JWT payload is only read for exp/iat; existence in Redis is what makes it active.
            var jwtOpt = jwtService.parseToken(token);
            if (jwtOpt.isEmpty()) {
                return Uni.createFrom().item(inactive());
            }
            JsonWebToken jwt = jwtOpt.get();
            Long exp = jwt.getClaim("exp");
            if (exp != null && exp * 1000 < System.currentTimeMillis()) {
                return Uni.createFrom().item(inactive());
            }
            IntrospectionResponse response = IntrospectionResponse.builder()
                    .active(true)
                    .scope(String.join(" ", data.getScopes()))
                    .clientId(data.getClientId())
                    .sub(data.getUserId())
                    .tokenType("refresh_token")
                    .exp(exp)
                    .iat(jwt.getClaim("iat"))
                    .iss(jwtService.getIssuer())
                    .aud(data.getClientId())
                    .build();
            return cacheService.isRevokedForUser(data.getUserId(), data.getIssuedAt())
                    .map(revoked -> Boolean.TRUE.equals(revoked) ? inactive() : response);
        });
    }

    private IntrospectionResponse inactive() {
        return IntrospectionResponse.builder().active(false).build();
    }
}
