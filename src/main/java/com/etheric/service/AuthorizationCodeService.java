package com.etheric.service;

import com.etheric.config.EthericTtlConfig;
import com.etheric.model.AuthorizationCodeData;
import com.etheric.model.AuthorizationRequestState;
import com.etheric.repository.AuthorizationCodeRepository;
import com.etheric.util.OAuthRedirectBuilder;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.RequiredArgsConstructor;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.time.Instant;

/**
 * Issues authorization codes (Redis primary, PostgreSQL backup).
 */
@ApplicationScoped
@RequiredArgsConstructor
public class AuthorizationCodeService {

    private static final Logger LOG = Logger.getLogger(AuthorizationCodeService.class);

    private final CacheService cacheService;
    private final JwtService jwtService;
    private final EthericTtlConfig ttlConfig;
    private final AuthorizationCodeRepository authorizationCodeRepository;

    public Uni<Response> issueCodeAndRedirect(String userId, AuthorizationRequestState requestState,
                                              String state) {
        String code = jwtService.generateAuthorizationCode();
        long ttl = ttlConfig.authorizationCodeLifetime();
        AuthorizationCodeData codeData = new AuthorizationCodeData(
                requestState.getClientId(), userId, requestState.getRedirectUri(),
                requestState.getScope(), requestState.getCodeChallenge(),
                requestState.getCodeChallengeMethod(), requestState.getNonce());

        Instant expiresAt = Instant.now().plusSeconds(ttl);

        return cacheService.saveAuthorizationCode(code, codeData, ttl)
                .flatMap(v -> authorizationCodeRepository.saveBackup(code, codeData, expiresAt)
                        .onFailure().invoke(e -> LOG.warnf("PG auth code backup failed for code: %s", e.getMessage()))
                        .onFailure().recoverWithNull())
                .flatMap(v -> cacheService.deleteAuthorizationRequestState(state))
                .replaceWith(Response.seeOther(OAuthRedirectBuilder.authorizationSuccess(
                        requestState.getRedirectUri(), code, requestState.getState())).build());
    }

    /**
     * Records in the PostgreSQL backup that the code was consumed. The Redis entry is claimed
     * separately and atomically by {@code CacheService.consumeAuthorizationCode}.
     */
    public Uni<Void> markCodeConsumed(String code) {
        return authorizationCodeRepository.markUsed(code)
                .onFailure().invoke(e -> LOG.warnf("PG auth code mark-used failed: %s", e.getMessage()))
                .onFailure().recoverWithNull()
                .replaceWithVoid();
    }
}
