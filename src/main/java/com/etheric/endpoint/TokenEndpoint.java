package com.etheric.endpoint;

import com.etheric.logging.SecurityAuditLogger;
import com.etheric.service.TokenPolicyService;
import com.etheric.service.UserClientMembershipService;
import com.etheric.entity.User;
import com.etheric.exception.OAuthError;
import com.etheric.exception.OAuthException;
import com.etheric.model.AccessTokenData;
import com.etheric.model.AuthorizationCodeData;
import com.etheric.model.RefreshTokenData;
import com.etheric.model.TokenResponse;
import com.etheric.repository.ClientRepository;
import com.etheric.repository.UserRepository;
import com.etheric.service.AuthorizationCodeService;
import com.etheric.service.CacheService;
import com.etheric.service.ClientAuthService;
import com.etheric.service.JwtService;
import com.etheric.util.ClientIpResolver;
import com.etheric.util.PkceUtil;
import com.etheric.util.ScopeUtil;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpServerRequest;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.UUID;

/**
 * OAuth 2.0 Token Endpoint ({@code POST /token}).
 * <p>
 * Tokens are only issued to users that still exist, are enabled and may use the client
 * (membership), so disabling a user or revoking access takes effect on the next token request.
 */
@Path("/token")
public class TokenEndpoint {

    private static final Logger LOG = Logger.getLogger(TokenEndpoint.class);

    private final CacheService cacheService;
    private final JwtService jwtService;
    private final ClientRepository clientRepository;
    private final UserRepository userRepository;
    private final ClientAuthService clientAuthService;
    private final AuthorizationCodeService authorizationCodeService;
    private final TokenPolicyService tokenPolicyService;
    private final UserClientMembershipService membershipService;
    private final SecurityAuditLogger securityAuditLogger;

    @Inject
    public TokenEndpoint(CacheService cacheService,
                         JwtService jwtService,
                         ClientRepository clientRepository,
                         UserRepository userRepository,
                         ClientAuthService clientAuthService,
                         AuthorizationCodeService authorizationCodeService,
                         TokenPolicyService tokenPolicyService,
                         UserClientMembershipService membershipService,
                         SecurityAuditLogger securityAuditLogger) {
        this.cacheService = cacheService;
        this.jwtService = jwtService;
        this.clientRepository = clientRepository;
        this.userRepository = userRepository;
        this.clientAuthService = clientAuthService;
        this.authorizationCodeService = authorizationCodeService;
        this.tokenPolicyService = tokenPolicyService;
        this.membershipService = membershipService;
        this.securityAuditLogger = securityAuditLogger;
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Uni<Response> token(
            @FormParam("grant_type") String grantType,
            @FormParam("code") String code,
            @FormParam("redirect_uri") String redirectUri,
            @FormParam("client_id") String clientId,
            @FormParam("client_secret") String clientSecret,
            @FormParam("code_verifier") String codeVerifier,
            @FormParam("refresh_token") String refreshToken,
            @FormParam("scope") List<String> scope,
            @Context HttpHeaders headers,
            @Context HttpServerRequest request) {

        if (grantType == null) {
            throw new OAuthException(OAuthError.INVALID_REQUEST, null, null);
        }
        // RFC 6749 §3.3: scope is a space-delimited list in one parameter (repetition also accepted).
        List<String> requestedScopes = ScopeUtil.parseScope(scope);

        return switch (grantType) {
            case "authorization_code" ->
                    handleAuthorizationCode(code, redirectUri, clientId, clientSecret, codeVerifier,
                            requestedScopes, headers, request);
            case "refresh_token" ->
                    handleRefreshToken(refreshToken, clientId, clientSecret, requestedScopes, headers, request);
            default -> Uni.createFrom().failure(new OAuthException(OAuthError.UNSUPPORTED_GRANT_TYPE, null, null));
        };
    }

    private Uni<Response> handleAuthorizationCode(String code, String redirectUri, String clientId,
                                                   String clientSecret, String codeVerifier,
                                                   List<String> requestedScopes, HttpHeaders headers,
                                                   HttpServerRequest request) {
        ClientAuthService.ClientCredentials creds =
                clientAuthService.resolveCredentials(clientId, clientSecret, headers);
        if (code == null || redirectUri == null || creds.clientId() == null) {
            throw new OAuthException(OAuthError.INVALID_REQUEST, null, null);
        }
        String resolvedClientId = creds.clientId();
        long issuedAt = System.currentTimeMillis();

        // The code is only peeked at first: a client that fails authentication must not burn it.
        return cacheService.getAuthorizationCode(code)
                .flatMap(peeked -> {
                    if (peeked == null) {
                        return Uni.createFrom().failure(invalidGrant());
                    }
                    return clientAuthService.authenticateForTokenEndpoint(
                                    clientId, clientSecret, headers, hasPkceChallenge(peeked))
                            .flatMap(client -> requireGrantType(resolvedClientId, "authorization_code"))
                            // Claimed atomically: of two racing requests, exactly one gets past here.
                            .flatMap(ignored -> cacheService.consumeAuthorizationCode(code))                            .flatMap(codeData -> redeemAuthorizationCode(codeData, code, redirectUri,
                                    resolvedClientId, codeVerifier, requestedScopes, issuedAt, request));
                });
    }

    private Uni<Response> redeemAuthorizationCode(AuthorizationCodeData codeData, String code, String redirectUri,
                                                  String clientId, String codeVerifier,
                                                  List<String> requestedScopes, long issuedAt,
                                                  HttpServerRequest request) {
        if (codeData == null) {
            return Uni.createFrom().failure(invalidGrant());
        }
        return authorizationCodeService.markCodeConsumed(code)
                .flatMap(ignored -> validateAuthorizationCode(codeData, redirectUri, clientId, codeVerifier))
                .flatMap(validated -> issueForActiveUser(validated.getUserId(), clientId,
                        ScopeUtil.resolveGrantedScopes(requestedScopes, validated.getScopes()),
                        validated.getNonce(), issuedAt, null, request));
    }

    private static boolean hasPkceChallenge(AuthorizationCodeData codeData) {
        return codeData != null
                && codeData.getCodeChallenge() != null
                && !codeData.getCodeChallenge().isBlank();
    }

    private Uni<AuthorizationCodeData> validateAuthorizationCode(AuthorizationCodeData codeData,
                                                                 String redirectUri, String clientId,
                                                                 String codeVerifier) {
        if (!clientId.equals(codeData.getClientId())) {
            return Uni.createFrom().failure(invalidGrant());
        }
        if (!PkceUtil.verify(codeVerifier, codeData.getCodeChallenge(), codeData.getCodeChallengeMethod())) {
            return Uni.createFrom().failure(invalidGrant());
        }
        if (!codeData.getRedirectUri().equals(redirectUri)) {
            return Uni.createFrom().failure(invalidGrant());
        }
        return Uni.createFrom().item(codeData);
    }

    private Uni<Response> handleRefreshToken(String refreshToken, String clientId,
                                             String clientSecret, List<String> requestedScopes,
                                             HttpHeaders headers, HttpServerRequest request) {
        ClientAuthService.ClientCredentials creds =
                clientAuthService.resolveCredentials(clientId, clientSecret, headers);
        if (refreshToken == null || creds.clientId() == null) {
            throw new OAuthException(OAuthError.INVALID_REQUEST, null, null);
        }
        String resolvedClientId = creds.clientId();
        String ip = ClientIpResolver.resolve(request);
        // Taken before the revocation check: a token issued after a revocation must be newer than it.
        long issuedAt = System.currentTimeMillis();

        return clientAuthService.authenticateForTokenEndpoint(clientId, clientSecret, headers, true)
                .flatMap(client -> requireGrantType(resolvedClientId, "refresh_token"))
                .flatMap(ignored -> cacheService.getRefreshToken(refreshToken))
                .flatMap(refreshTokenData -> {
                    if (refreshTokenData == null) {
                        securityAuditLogger.refreshTokenReuse(resolvedClientId, ip);
                        return Uni.createFrom().failure(invalidGrant());
                    }
                    if (!resolvedClientId.equals(refreshTokenData.getClientId())) {
                        return Uni.createFrom().failure(invalidGrant());
                    }
                    List<String> grantedScopes = ScopeUtil.resolveGrantedScopes(requestedScopes, refreshTokenData.getScopes());
                    return cacheService.isRevokedForUser(refreshTokenData.getUserId(), refreshTokenData.getIssuedAt())
                            .flatMap(revoked -> {
                                if (Boolean.TRUE.equals(revoked)) {
                                    securityAuditLogger.refreshTokenRevoked(resolvedClientId, ip);
                                    return Uni.createFrom().failure(invalidGrant());
                                }
                                return issueForActiveUser(refreshTokenData.getUserId(), resolvedClientId, grantedScopes,
                                        null, issuedAt, refreshToken, request);
                            });
                });
    }

    private Uni<Void> requireGrantType(String clientId, String grantType) {
        return clientRepository.isGrantTypeSupported(clientId, grantType).flatMap(supported -> {
            if (!Boolean.TRUE.equals(supported)) {
                return Uni.createFrom().failure(new OAuthException(OAuthError.UNAUTHORIZED_CLIENT, null, null));
            }
            return Uni.createFrom().voidItem();
        });
    }

    /**
     * Issues tokens only when the user may still use the client: enabled state and membership are
     * re-checked because they can change at any time after the first token was issued.
     */
    private Uni<Response> issueForActiveUser(String userId, String clientId, List<String> grantedScopes,
                                             String nonce, long issuedAt, String oldRefreshToken,
                                             HttpServerRequest request) {
        return membershipService.canAuthenticate(userId, clientId).flatMap(active -> {
            if (!Boolean.TRUE.equals(active)) {
                LOG.warnf("Token issuance refused: user %s is disabled, unknown or not allowed for client %s",
                        userId, clientId);
                return Uni.createFrom().failure(invalidGrant());
            }
            return issueTokenResponse(userId, clientId, grantedScopes, nonce, issuedAt, oldRefreshToken, request);
        });
    }

    private Uni<Response> issueTokenResponse(String userId, String clientId,
                                             List<String> grantedScopes, String nonce,
                                             long issuedAt, String oldRefreshToken,
                                             HttpServerRequest request) {
        boolean includeIdToken = grantedScopes.contains("openid");

        return tokenPolicyService.resolveForClient(clientId).flatMap(lifetimes -> {
            long accessTtl = lifetimes.getAccessTokenLifetimeSeconds();
            long refreshTtl = lifetimes.getRefreshTokenLifetimeSeconds();

            return resolveUser(userId).flatMap(user -> {
                if (user == null || !user.enabled) {
                    LOG.warnf("Token issuance refused: user %s is disabled or unknown", userId);
                    return Uni.createFrom().failure(invalidGrant());
                }
                List<String> roles = user.roles != null ? user.roles : List.of("user");
                String email = user.email;
                String username = user.username;
                String accessToken = jwtService.generateAccessToken(
                        userId, roles, grantedScopes, accessTtl, email, username);
                String refreshToken = jwtService.generateRefreshToken(userId, roles, grantedScopes, refreshTtl);
                String idToken = includeIdToken
                        ? jwtService.generateIdToken(
                                userId, clientId, nonce, grantedScopes, email, username, accessTtl)
                        : null;

                AccessTokenData accessData = new AccessTokenData(
                        userId, clientId, grantedScopes, System.currentTimeMillis() / 1000 + accessTtl, issuedAt);
                RefreshTokenData refreshData = new RefreshTokenData(userId, clientId, grantedScopes, issuedAt);
                TokenResponse tokenResponse = new TokenResponse(
                        accessToken, "Bearer", accessTtl, refreshToken,
                        String.join(" ", grantedScopes), idToken);

                Uni<Void> persistTokens = oldRefreshToken != null
                        ? cacheService.rotateRefreshTokenAtomically(
                                oldRefreshToken, accessToken, accessData, accessTtl,
                                refreshToken, refreshData, refreshTtl)
                                .flatMap(rotated -> {
                                    if (!Boolean.TRUE.equals(rotated)) {
                                        securityAuditLogger.refreshTokenReuse(
                                                clientId, ClientIpResolver.resolve(request));
                                        return Uni.createFrom().failure(invalidGrant());
                                    }
                                    return Uni.createFrom().voidItem();
                                })
                        : cacheService.saveTokenPairAtomically(
                                accessToken, accessData, accessTtl,
                                refreshToken, refreshData, refreshTtl);

                return persistTokens.replaceWith(Response.ok(tokenResponse).build());
            });
        });
    }

    private static OAuthException invalidGrant() {
        return new OAuthException(OAuthError.INVALID_GRANT, null, null);
    }

    private Uni<User> resolveUser(String userId) {
        UUID id;
        try {
            id = userId == null ? null : UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            id = null;
        }
        if (id == null) {
            return Uni.createFrom().nullItem();
        }
        return userRepository.findUserById(id).map(opt -> opt.orElse(null));
    }
}
