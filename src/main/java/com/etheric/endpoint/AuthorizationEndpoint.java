package com.etheric.endpoint;

import com.etheric.config.EthericTtlConfig;
import com.etheric.exception.OAuthError;
import com.etheric.exception.OAuthException;
import com.etheric.model.AuthorizationRequestState;
import com.etheric.repository.ClientRepository;
import com.etheric.service.AuthorizationCodeService;
import com.etheric.service.ConsentService;
import com.etheric.service.TokenPolicyService;
import com.etheric.service.UserClientMembershipService;
import com.etheric.service.CacheService;
import com.etheric.logging.SecurityAuditLogger;
import com.etheric.util.OAuthRedirectBuilder;
import com.etheric.util.PkceUtil;
import com.etheric.util.ScopeUtil;
import com.etheric.util.SessionCookieFactory;
import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Map;

/**
 * OAuth 2.0 Authorization Endpoint ({@code GET /authorize}).
 * <p>
 * The client and {@code redirect_uri} are validated before anything is redirected to
 * (RFC 6749 §4.1.2.1): an unknown or disabled client, or a redirection URI that is not
 * registered for it, gets the local error page instead of a redirect.
 */
@Path("/authorize")
public class AuthorizationEndpoint {

    private static final Logger LOG = Logger.getLogger(AuthorizationEndpoint.class);

    private final ClientRepository clientRepository;
    private final CacheService cacheService;
    private final AuthorizationCodeService authorizationCodeService;
    private final EthericTtlConfig ttlConfig;
    private final SessionCookieFactory sessionCookieFactory;
    private final TokenPolicyService tokenPolicyService;
    private final ConsentService consentService;
    private final UserClientMembershipService membershipService;
    private final SecurityAuditLogger securityAuditLogger;
    private final OAuthErrorPage errorPage;

    public AuthorizationEndpoint(OAuthFlowSupport flow, EthericTtlConfig ttlConfig, OAuthErrorPage errorPage) {
        this.clientRepository = flow.clients();
        this.cacheService = flow.cache();
        this.authorizationCodeService = flow.codes();
        this.ttlConfig = ttlConfig;
        this.sessionCookieFactory = flow.cookies();
        this.tokenPolicyService = flow.tokenPolicy();
        this.consentService = flow.consent();
        this.membershipService = flow.membership();
        this.securityAuditLogger = flow.audit();
        this.errorPage = errorPage;
    }

    @GET
    public Uni<Response> authorize(
            @QueryParam("response_type") String responseType,
            @QueryParam("client_id") String clientId,
            @QueryParam("redirect_uri") String redirectUri,
            @QueryParam("state") String state,
            @QueryParam("scope") List<String> scope,
            @QueryParam("code_challenge") String codeChallenge,
            @QueryParam("code_challenge_method") String codeChallengeMethod,
            @QueryParam("nonce") String nonce,
            @Context HttpHeaders headers) {

        LOG.debugf("Authorization request: responseType=%s, clientId=%s, state=%s", responseType, clientId, state);

        if (isBlank(clientId) || isBlank(redirectUri)) {
            // Without a client and a redirection URI there is no trusted place to redirect to.
            throw new OAuthException(OAuthError.INVALID_REQUEST, 400);
        }

        List<String> requestedScopes = ScopeUtil.parseScope(scope);
        return clientRepository.findByClientId(clientId).flatMap(clientOpt -> {
            if (clientOpt.isEmpty() || !clientOpt.get().enabled) {
                return errorPage.render(OAuthError.UNAUTHORIZED_CLIENT);
            }
            return clientRepository.isRedirectUriValid(clientId, redirectUri).flatMap(registered -> {
                if (!Boolean.TRUE.equals(registered)) {
                    return errorPage.render(OAuthError.INVALID_REQUEST);
                }
                return finishAuthorization(responseType, clientId, redirectUri, state, requestedScopes,
                        codeChallenge, codeChallengeMethod, nonce, headers);
            });
        });
    }

    /** Continues with checks that may safely redirect back to the already validated client URI. */
    private Uni<Response> finishAuthorization(String responseType, String clientId, String redirectUri,
                                              String state, List<String> requestedScopes, String codeChallenge,
                                              String codeChallengeMethod, String nonce, HttpHeaders headers) {
        if (responseType == null || state == null) {
            throw new OAuthException(OAuthError.INVALID_REQUEST, redirectUri, state);
        }
        if (!"code".equals(responseType)) {
            throw new OAuthException(OAuthError.UNSUPPORTED_RESPONSE_TYPE, redirectUri, state);
        }

        String resolvedMethod = resolvePkceMethod(codeChallenge, codeChallengeMethod, redirectUri, state);

        AuthorizationRequestState requestState = new AuthorizationRequestState(
                clientId, redirectUri, requestedScopes, state, null, codeChallenge, resolvedMethod, nonce);

        return clientRepository.isScopeValid(clientId, requestedScopes).flatMap(scopeValid -> {
            if (!Boolean.TRUE.equals(scopeValid)) {
                return Uni.createFrom().failure(new OAuthException(OAuthError.INVALID_SCOPE, redirectUri, state));
            }
            return cacheService.saveAuthorizationRequestState(state, requestState, ttlConfig.requestStateLifetime())
                    .replaceWith(requestState);
        }).flatMap(savedState -> enrichWithSession(savedState, state, headers))
                .flatMap(enriched -> redirectForUser(enriched, state));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String resolvePkceMethod(String codeChallenge, String codeChallengeMethod,
                                     String redirectUri, String state) {
        if (codeChallenge != null && !codeChallenge.isBlank()) {
            if ("plain".equals(codeChallengeMethod)) {
                throw new OAuthException(OAuthError.INVALID_REQUEST, redirectUri, state);
            }
            String method = (codeChallengeMethod == null || codeChallengeMethod.isBlank())
                    ? PkceUtil.METHOD_S256 : codeChallengeMethod;
            if (!PkceUtil.isSupportedMethod(method)) {
                throw new OAuthException(OAuthError.INVALID_REQUEST, redirectUri, state);
            }
            return method;
        }
        if (codeChallengeMethod != null && !codeChallengeMethod.isBlank()) {
            throw new OAuthException(OAuthError.INVALID_REQUEST, redirectUri, state);
        }
        return null;
    }

    private Uni<AuthorizationRequestState> enrichWithSession(AuthorizationRequestState requestState,
                                                             String state, HttpHeaders headers) {
        return tokenPolicyService.resolveOAuthPolicyForClient(requestState.getClientId())
                .flatMap(policy -> {
                    String sessionId = sessionCookieFactory.extractSessionId(headers, policy);
                    if (sessionId == null) {
                        return Uni.createFrom().item(requestState);
                    }
                    return cacheService.getSession(sessionId).flatMap(session -> {
                        if (session == null || session.getUserId() == null) {
                            return Uni.createFrom().item(requestState);
                        }
                        requestState.setUserId(session.getUserId());
                        return cacheService.saveAuthorizationRequestState(state, requestState, ttlConfig.requestStateLifetime())
                                .replaceWith(requestState);
                    });
                });
    }

    private Uni<Response> redirectForUser(AuthorizationRequestState requestState, String state) {
        if (requestState.getUserId() == null) {
            return Uni.createFrom().item(Response.seeOther(
                    OAuthRedirectBuilder.build("/login", Map.of("state", state))).build());
        }
        // Also holds for a user that was disabled after the session was created.
        return membershipService.canAuthenticate(requestState.getUserId(), requestState.getClientId())
                .flatMap(member -> {
                    if (!Boolean.TRUE.equals(member)) {
                        securityAuditLogger.accessDenied(
                                requestState.getUserId(), requestState.getClientId(), "not_a_member");
                        return Uni.createFrom().failure(new OAuthException(
                                OAuthError.ACCESS_DENIED, requestState.getRedirectUri(), state));
                    }
                    return consentService.getConsent(requestState.getUserId(), requestState.getClientId())
                            .flatMap(consent -> {
                                if (consent != null && ScopeUtil.coversScopes(consent.getScopes(), requestState.getScope())) {
                                    return authorizationCodeService.issueCodeAndRedirect(
                                            requestState.getUserId(), requestState, state);
                                }
                                return Uni.createFrom().item(Response.seeOther(
                                        OAuthRedirectBuilder.build("/consent", Map.of("state", state))).build());
                            });
                });
    }
}
