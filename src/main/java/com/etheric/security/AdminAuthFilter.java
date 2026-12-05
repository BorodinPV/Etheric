package com.etheric.security;

import com.etheric.config.EthericAdminConfig;
import com.etheric.repository.UserRepository;
import com.etheric.service.AdminConsoleAuthService;
import com.etheric.service.CacheService;
import com.etheric.util.AdminSessionCookieFactory;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.RequiredArgsConstructor;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Protects admin routes: JSON API via API key, console via ADMIN_SESSION cookie.
 */
@ApplicationScoped
@RequiredArgsConstructor
public class AdminAuthFilter {

    public static final String HEADER_NAME = "X-Admin-Api-Key";

    private static final Pattern STATIC_ASSET_PATH = Pattern.compile("^admin/[^/]+\\.(css|js)$");

    private static final Logger LOG = Logger.getLogger(AdminAuthFilter.class);

    private final EthericAdminConfig adminConfig;
    private final CacheService cacheService;
    private final UserRepository userRepository;

    @ServerRequestFilter(preMatching = true)
    public Uni<Response> filter(ContainerRequestContext requestContext) {
        String path = normalizePath(requestContext.getUriInfo().getPath());
        if (!path.startsWith("admin")) {
            return Uni.createFrom().nullItem();
        }

        if (isPublicPath(path)) {
            return Uni.createFrom().nullItem();
        }

        if (isJsonAdminApi(path)) {
            return validateApiKey(requestContext);
        }

        if (isConsolePath(path)) {
            return validateConsoleSession(requestContext, path);
        }

        return validateApiKey(requestContext);
    }

    private Uni<Response> validateApiKey(ContainerRequestContext requestContext) {
        String provided = requestContext.getHeaderString(HEADER_NAME);
        if (provided == null || provided.isBlank() || !secureEquals(provided, adminConfig.apiKey())) {
            return Uni.createFrom().item(Response.status(Response.Status.UNAUTHORIZED)
                    .type(MediaType.APPLICATION_JSON)
                    .entity(Map.of(
                            "error", "unauthorized",
                            "error_description", "Missing or invalid " + HEADER_NAME
                    ))
                    .build());
        }
        return Uni.createFrom().nullItem();
    }

    private Uni<Response> validateConsoleSession(ContainerRequestContext requestContext, String path) {
        String sessionId = AdminSessionCookieFactory.extractSessionIdFromCookie(
                requestContext.getHeaders().getFirst("Cookie"));
        if (sessionId == null) {
            return Uni.createFrom().item(redirectToLogin(path));
        }

        return cacheService.getAdminSession(sessionId).flatMap(session -> {
            if (session == null || session.getUserId() == null) {
                return Uni.createFrom().item(redirectToLogin(path));
            }
            // The admin role and enabled state are re-checked on every request, so revoking them
            // takes effect at once instead of when the session expires.
            return userRepository.findUserById(session.getUserId()).flatMap(userOpt -> {
                boolean stillAdmin = userOpt.isPresent() && userOpt.get().enabled
                        && AdminConsoleAuthService.hasAdminRole(userOpt.get().roles);
                if (!stillAdmin) {
                    LOG.warnf("Admin session ended: user %s is no longer an enabled admin", session.getUserId());
                    return cacheService.deleteAdminSession(sessionId)
                            .replaceWith(redirectToLogin(path));
                }
                requestContext.setProperty(AdminConsoleAuthService.SESSION_PROPERTY, session);
                requestContext.setProperty(AdminConsoleAuthService.SESSION_ID_PROPERTY, sessionId);
                return Uni.createFrom().nullItem();
            });
        });
    }

    private Response redirectToLogin(String path) {
        String target = adminConfig.loginPath();
        if (!loginRelativePath().equals(path)) {
            target += "?redirect_uri="
                    + java.net.URLEncoder.encode("/" + path, StandardCharsets.UTF_8);
        }
        return Response.seeOther(URI.create(target)).build();
    }

    private boolean isPublicPath(String path) {
        if (loginRelativePath().equals(path) || localeRelativePath().equals(path)) {
            return true;
        }
        return STATIC_ASSET_PATH.matcher(path).matches();
    }

    private boolean isConsolePath(String path) {
        String prefix = adminConfig.relativeConsolePath();
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private String loginRelativePath() {
        return adminConfig.relativeConsolePath() + "/login";
    }

    private String localeRelativePath() {
        return adminConfig.relativeConsolePath() + "/locale";
    }

    private static boolean isJsonAdminApi(String path) {
        return path.equals("admin/clients")
                || path.startsWith("admin/clients/")
                || path.equals("admin/users")
                || path.startsWith("admin/users/");
    }

    private static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        return path.startsWith("/") ? path.substring(1) : path;
    }

    private static boolean secureEquals(String left, String right) {
        if (left == null || right == null) {
            return left == null && right == null;
        }
        return MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }
}
