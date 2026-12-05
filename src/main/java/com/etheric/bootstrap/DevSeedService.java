package com.etheric.bootstrap;

import com.etheric.entity.Client;
import com.etheric.entity.ClientOAuthSettings;
import com.etheric.entity.User;
import com.etheric.model.ClientOAuthPolicy;
import com.etheric.repository.ClientRepository;
import com.etheric.repository.UserRepository;
import com.etheric.service.AdminConsoleAuthService;
import com.etheric.service.ClientAuthService;
import com.etheric.service.PasswordService;
import com.etheric.service.TokenPolicyService;
import com.etheric.service.UserClientMembershipService;
import io.quarkus.arc.profile.IfBuildProfile;
import io.quarkus.hibernate.reactive.panache.PanacheEntityBase;
import io.quarkus.hibernate.reactive.panache.common.WithTransaction;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.vertx.VertxContextSupport;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Seeds dev/test data when PostgreSQL tables are empty (after Flyway).
 * Dev profile also normalizes DB to the demo clients and two users (user + admin).
 */
@ApplicationScoped
@IfBuildProfile(anyOf = {"dev", "test"})
public class DevSeedService {

    private static final Logger LOG = Logger.getLogger(DevSeedService.class);

    static final String DEV_CLIENT_ID = "test-client";
    static final String DEV_CLIENT_SECRET = "secret";
    static final String CONFIDENTIAL_CLIENT_ID = "confidential-demo";
    @SuppressWarnings("java:S2068") // documented local-only seed credential
    static final String CONFIDENTIAL_CLIENT_SECRET = "confidential-secret";
    static final String VELES_FRONTEND_CLIENT_ID = "veles-frontend";
    @SuppressWarnings("java:S2068") // public client; hash only, never presented
    static final String VELES_FRONTEND_PLACEHOLDER_SECRET = "unused";

    private static final String ADMIN = "admin";
    @SuppressWarnings("java:S2068") // documented local-only seed credential
    private static final String DEV_USER_PASSWORD = "password";
    private static final String DEV_CLIENT_NAME = "Etheric Dev Application";
    private static final String CONFIDENTIAL_CLIENT_NAME = "Etheric Confidential Demo";
    private static final String VELES_FRONTEND_CLIENT_NAME = "Veles Web";
    // Descriptions are shown to end users on the consent screen, so they must be plain words.
    private static final String DEV_CLIENT_DESCRIPTION = "Учебное приложение — демонстрирует вход через Etheric.";
    private static final String CONFIDENTIAL_CLIENT_DESCRIPTION =
            "Учебное приложение — демонстрирует вход через Etheric для сайтов со своим сервером.";
    private static final String VELES_FRONTEND_CLIENT_DESCRIPTION = "Веб-версия мессенджера Veles.";

    private static final UUID DEV_CLIENT_UUID = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID CONFIDENTIAL_CLIENT_UUID = UUID.fromString("a0000000-0000-0000-0000-000000000002");
    private static final UUID VELES_FRONTEND_CLIENT_UUID = UUID.fromString("a0000000-0000-0000-0000-000000000003");
    private static final UUID DEV_USER_UUID = UUID.fromString("b0000000-0000-0000-0000-000000000001");
    private static final UUID DEV_ADMIN_UUID = UUID.fromString("b0000000-0000-0000-0000-000000000002");

    private static final List<String> DEV_CLIENT_REDIRECT_URIS = List.of(
            "http://localhost:8080/callback",
            "http://localhost:3000/callback",
            "http://localhost:5173/callback",
            "http://localhost:5173/");

    private static final List<String> CONFIDENTIAL_CLIENT_REDIRECT_URIS = List.of(
            "http://localhost:5174/callback",
            "http://localhost:5174/");

    /** Veles web is served from Spring {@code /veles} locally (port 8090) or nginx at site root. */
    private static final List<String> VELES_FRONTEND_REDIRECT_URIS = List.of(
            "http://localhost:8090/veles",
            "http://localhost:8090/veles/",
            "http://localhost:8090/veles/index.html",
            "http://127.0.0.1:8090/veles",
            "http://127.0.0.1:8090/veles/",
            "http://127.0.0.1:8090/veles/index.html",
            "http://localhost:8080/veles",
            "http://localhost:8080/veles/",
            "http://localhost:8080/veles/index.html",
            "https://ring-app.ru/",
            "https://ring-app.ru/index.html");

    private final ClientRepository clientRepository;
    private final TokenPolicyService tokenPolicyService;
    private final UserRepository userRepository;
    private final PasswordService passwordService;
    private final UserClientMembershipService membershipService;
    private final String quarkusProfile;

    @Inject
    public DevSeedService(ClientRepository clientRepository,
                          TokenPolicyService tokenPolicyService,
                          UserRepository userRepository,
                          PasswordService passwordService,
                          UserClientMembershipService membershipService,
                          @ConfigProperty(name = "quarkus.profile") String quarkusProfile) {
        this.clientRepository = clientRepository;
        this.tokenPolicyService = tokenPolicyService;
        this.userRepository = userRepository;
        this.passwordService = passwordService;
        this.membershipService = membershipService;
        this.quarkusProfile = quarkusProfile;
    }

    void onStart(@Observes StartupEvent event) {
        try {
            VertxContextSupport.subscribeAndAwait(() ->
                    seedIfEmpty()
                            .chain(v -> normalizeDevSeedIfDev())
                            .chain(v -> ensureDevClient())
                            .chain(v -> ensureConfidentialClient())
                            .chain(v -> ensureVelesFrontendClient())
                            .chain(v -> ensureDevUser())
                            .chain(v -> ensureAdminUser())
                            .chain(v -> ensureDevMemberships()));
            LOG.info("Dev seed check completed");
        } catch (Throwable error) {
            LOG.error("Dev seed failed", error);
        }
    }

    @WithTransaction
    Uni<Void> seedIfEmpty() {
        return PanacheEntityBase.getSession()
                .flatMap(session -> session.createQuery("select count(c) from Client c", Long.class).getSingleResult())
                .flatMap(count -> {
                    if (count > 0) {
                        return Uni.createFrom().voidItem();
                    }
                    LOG.info("Seeding demo clients (test-client, confidential-demo, veles-frontend), user, and admin");
                    return clientRepository.persistClient(createDevClient())
                            .flatMap(c -> clientRepository.persistClient(createConfidentialClient()))
                            .flatMap(c -> clientRepository.persistClient(createVelesFrontendClient()))
                            .flatMap(c -> userRepository.persist(createDevUser()))
                            .flatMap(u -> userRepository.persist(createAdminUser()))
                            .replaceWithVoid();
                });
    }

    Uni<Void> normalizeDevSeedIfDev() {
        if (!"dev".equals(quarkusProfile)) {
            return Uni.createFrom().voidItem();
        }
        return normalizeDevSeed();
    }

    @WithTransaction
    Uni<Void> normalizeDevSeed() {
        return clientRepository.deleteAllExceptClientIds(
                        List.of(DEV_CLIENT_ID, CONFIDENTIAL_CLIENT_ID, VELES_FRONTEND_CLIENT_ID))
                .flatMap(deletedClients -> {
                    if (deletedClients > 0) {
                        LOG.infof("Removed %d extra dev client(s); keeping '%s', '%s' and '%s'",
                                deletedClients, DEV_CLIENT_ID, CONFIDENTIAL_CLIENT_ID, VELES_FRONTEND_CLIENT_ID);
                    }
                    return userRepository.deleteAllExceptUsernames("user", ADMIN);
                })
                .flatMap(deletedUsers -> {
                    if (deletedUsers > 0) {
                        LOG.infof("Removed %d extra dev user(s); keeping 'user' and '%s'", deletedUsers, ADMIN);
                    }
                    return Uni.createFrom().voidItem();
                });
    }

    @WithTransaction
    Uni<Void> ensureDevClient() {
        return clientRepository.findByClientId(DEV_CLIENT_ID).flatMap(existing -> {
            if (existing.isEmpty()) {
                LOG.info("Creating dev client (test-client)");
                return clientRepository.persistClient(createDevClient()).replaceWithVoid();
            }
            Client client = existing.get();
            boolean changed = false;
            List<String> uris = new ArrayList<>(client.redirectUris);
            for (String uri : DEV_CLIENT_REDIRECT_URIS) {
                if (!uris.contains(uri)) {
                    uris.add(uri);
                    changed = true;
                }
            }
            if (!DEV_CLIENT_NAME.equals(client.clientName)) {
                client.clientName = DEV_CLIENT_NAME;
                changed = true;
            }
            if (!DEV_CLIENT_DESCRIPTION.equals(client.clientDescription)) {
                client.clientDescription = DEV_CLIENT_DESCRIPTION;
                changed = true;
            }
            if (!passwordService.verifyPassword(DEV_CLIENT_SECRET, client.clientSecretHash)) {
                LOG.info("Resetting dev client secret to default (test-client/secret)");
                client.clientSecretHash = passwordService.hashPassword(DEV_CLIENT_SECRET);
                changed = true;
            }
            boolean expectedSecure = !"dev".equals(quarkusProfile);
            if (client.sessionCookieSecure != expectedSecure) {
                client.sessionCookieSecure = expectedSecure;
                changed = true;
                LOG.infof("Applying %s profile: session_cookie_secure=%s on test-client",
                        quarkusProfile, expectedSecure);
            }
            if (!ClientAuthService.AUTH_METHOD_NONE.equals(client.tokenEndpointAuthMethod)) {
                client.tokenEndpointAuthMethod = ClientAuthService.AUTH_METHOD_NONE;
                changed = true;
            }
            if (client.requireMembership) {
                client.requireMembership = false;
                changed = true;
            }
            if (!changed) {
                return Uni.createFrom().voidItem();
            }
            LOG.info("Updating dev client (test-client) redirect URIs / secret / OAuth settings");
            client.redirectUris = uris;
            return clientRepository.updateClient(client);
        });
    }

    @WithTransaction
    Uni<Void> ensureConfidentialClient() {
        return clientRepository.findByClientId(CONFIDENTIAL_CLIENT_ID).flatMap(existing -> {
            if (existing.isEmpty()) {
                LOG.info("Creating confidential demo client (confidential-demo)");
                return clientRepository.persistClient(createConfidentialClient()).replaceWithVoid();
            }
            Client client = existing.get();
            boolean changed = false;
            List<String> uris = new ArrayList<>(client.redirectUris);
            for (String uri : CONFIDENTIAL_CLIENT_REDIRECT_URIS) {
                if (!uris.contains(uri)) {
                    uris.add(uri);
                    changed = true;
                }
            }
            if (!CONFIDENTIAL_CLIENT_NAME.equals(client.clientName)) {
                client.clientName = CONFIDENTIAL_CLIENT_NAME;
                changed = true;
            }
            if (!CONFIDENTIAL_CLIENT_DESCRIPTION.equals(client.clientDescription)) {
                client.clientDescription = CONFIDENTIAL_CLIENT_DESCRIPTION;
                changed = true;
            }
            if (!passwordService.verifyPassword(CONFIDENTIAL_CLIENT_SECRET, client.clientSecretHash)) {
                LOG.info("Resetting confidential demo client secret to default");
                client.clientSecretHash = passwordService.hashPassword(CONFIDENTIAL_CLIENT_SECRET);
                changed = true;
            }
            boolean expectedSecure = !"dev".equals(quarkusProfile);
            if (client.sessionCookieSecure != expectedSecure) {
                client.sessionCookieSecure = expectedSecure;
                changed = true;
            }
            if (!ClientAuthService.AUTH_METHOD_CLIENT_SECRET_BASIC.equals(client.tokenEndpointAuthMethod)) {
                client.tokenEndpointAuthMethod = ClientAuthService.AUTH_METHOD_CLIENT_SECRET_BASIC;
                changed = true;
            }
            if (!client.requireMembership) {
                client.requireMembership = true;
                changed = true;
            }
            if (!changed) {
                return Uni.createFrom().voidItem();
            }
            client.redirectUris = uris;
            return clientRepository.updateClient(client);
        });
    }

    @WithTransaction
    Uni<Void> ensureVelesFrontendClient() {
        return clientRepository.findByClientId(VELES_FRONTEND_CLIENT_ID).flatMap(existing -> {
            if (existing.isEmpty()) {
                LOG.info("Creating Veles web client (veles-frontend)");
                return clientRepository.persistClient(createVelesFrontendClient()).replaceWithVoid();
            }
            Client client = existing.get();
            boolean changed = false;
            List<String> uris = new ArrayList<>(client.redirectUris);
            for (String uri : VELES_FRONTEND_REDIRECT_URIS) {
                if (!uris.contains(uri)) {
                    uris.add(uri);
                    changed = true;
                }
            }
            if (!VELES_FRONTEND_CLIENT_NAME.equals(client.clientName)) {
                client.clientName = VELES_FRONTEND_CLIENT_NAME;
                changed = true;
            }
            if (!VELES_FRONTEND_CLIENT_DESCRIPTION.equals(client.clientDescription)) {
                client.clientDescription = VELES_FRONTEND_CLIENT_DESCRIPTION;
                changed = true;
            }
            boolean expectedSecure = !"dev".equals(quarkusProfile);
            if (client.sessionCookieSecure != expectedSecure) {
                client.sessionCookieSecure = expectedSecure;
                changed = true;
            }
            if (!ClientAuthService.AUTH_METHOD_NONE.equals(client.tokenEndpointAuthMethod)) {
                client.tokenEndpointAuthMethod = ClientAuthService.AUTH_METHOD_NONE;
                changed = true;
            }
            if (client.requireMembership) {
                client.requireMembership = false;
                changed = true;
            }
            if (!changed) {
                return Uni.createFrom().voidItem();
            }
            LOG.info("Updating Veles web client (veles-frontend) redirect URIs / OAuth settings");
            client.redirectUris = uris;
            return clientRepository.updateClient(client);
        });
    }

    @WithTransaction
    Uni<Void> ensureDevUser() {
        return userRepository.findByUsername("user").flatMap(existing -> {
            if (existing.isPresent()) {
                User user = existing.get();
                if (passwordService.verifyPassword(DEV_USER_PASSWORD, user.passwordHash)) {
                    return Uni.createFrom().voidItem();
                }
                LOG.info("Resetting dev user password to default (user/password)");
                user.passwordHash = passwordService.hashPassword(DEV_USER_PASSWORD);
                return userRepository.updateUser(user);
            }
            LOG.info("Creating dev user (user/password)");
            return userRepository.persist(createDevUser()).replaceWithVoid();
        });
    }

    @WithTransaction
    Uni<Void> ensureAdminUser() {
        return userRepository.findByUsername(ADMIN).flatMap(existing -> {
            if (existing.isPresent()) {
                User user = existing.get();
                boolean needsRole = !AdminConsoleAuthService.hasAdminRole(user.roles);
                boolean needsPasswordReset = !passwordService.verifyPassword(ADMIN, user.passwordHash);
                if (!needsRole && !needsPasswordReset) {
                    return Uni.createFrom().voidItem();
                }
                if (needsRole) {
                    LOG.infof("Adding admin role to existing user '%s'", ADMIN);
                    user.roles = List.of(ADMIN, "user");
                }
                if (needsPasswordReset) {
                    LOG.infof("Resetting dev admin password to default (%s/%s)", ADMIN, ADMIN);
                    user.passwordHash = passwordService.hashPassword(ADMIN);
                }
                return userRepository.updateUser(user);
            }
            LOG.infof("Creating dev admin user (%s/%s)", ADMIN, ADMIN);
            return userRepository.persist(createAdminUser()).replaceWithVoid();
        });
    }

    Uni<Void> ensureDevMemberships() {
        return userRepository.findByUsername("user").flatMap(userOpt ->
                userRepository.findByUsername(ADMIN).flatMap(adminOpt -> {
                    Uni<Void> chain = Uni.createFrom().voidItem();
                    if (userOpt.isPresent()) {
                        UUID userId = userOpt.get().id;
                        chain = chain
                                .chain(() -> membershipService.ensureMembership(userId, DEV_CLIENT_ID))
                                .chain(() -> membershipService.ensureMembership(userId, CONFIDENTIAL_CLIENT_ID));
                    }
                    if (adminOpt.isPresent()) {
                        UUID adminId = adminOpt.get().id;
                        chain = chain
                                .chain(() -> membershipService.ensureMembership(adminId, DEV_CLIENT_ID))
                                .chain(() -> membershipService.ensureMembership(adminId, CONFIDENTIAL_CLIENT_ID));
                    }
                    return chain;
                }));
    }

    private Client createDevClient() {
        ClientOAuthPolicy defaults = tokenPolicyService.defaultOAuthPolicy();
        boolean secure = !"dev".equals(quarkusProfile);
        Client client = new Client(
                DEV_CLIENT_UUID,
                DEV_CLIENT_ID,
                passwordService.hashPassword(DEV_CLIENT_SECRET),
                DEV_CLIENT_NAME,
                new ArrayList<>(DEV_CLIENT_REDIRECT_URIS),
                List.of("openid", "profile", "email"),
                List.of("authorization_code", "refresh_token"),
                true,
                OffsetDateTime.now(ZoneOffset.UTC),
                DEV_CLIENT_DESCRIPTION,
                new ClientOAuthSettings(
                        (int) defaults.getAccessTokenLifetimeSeconds(),
                        (int) defaults.getRefreshTokenLifetimeSeconds(),
                        (int) defaults.getSessionLifetimeSeconds(),
                        defaults.getSessionCookieName(),
                        secure)
        );
        client.tokenEndpointAuthMethod = ClientAuthService.AUTH_METHOD_NONE;
        client.requireMembership = false;
        return client;
    }

    private Client createConfidentialClient() {
        ClientOAuthPolicy defaults = tokenPolicyService.defaultOAuthPolicy();
        boolean secure = !"dev".equals(quarkusProfile);
        Client client = new Client(
                CONFIDENTIAL_CLIENT_UUID,
                CONFIDENTIAL_CLIENT_ID,
                passwordService.hashPassword(CONFIDENTIAL_CLIENT_SECRET),
                CONFIDENTIAL_CLIENT_NAME,
                new ArrayList<>(CONFIDENTIAL_CLIENT_REDIRECT_URIS),
                List.of("openid", "profile", "email"),
                List.of("authorization_code", "refresh_token"),
                true,
                OffsetDateTime.now(ZoneOffset.UTC),
                CONFIDENTIAL_CLIENT_DESCRIPTION,
                new ClientOAuthSettings(
                        (int) defaults.getAccessTokenLifetimeSeconds(),
                        (int) defaults.getRefreshTokenLifetimeSeconds(),
                        (int) defaults.getSessionLifetimeSeconds(),
                        defaults.getSessionCookieName(),
                        secure)
        );
        client.tokenEndpointAuthMethod = ClientAuthService.AUTH_METHOD_CLIENT_SECRET_BASIC;
        return client;
    }

    private Client createVelesFrontendClient() {
        ClientOAuthPolicy defaults = tokenPolicyService.defaultOAuthPolicy();
        boolean secure = !"dev".equals(quarkusProfile);
        Client client = new Client(
                VELES_FRONTEND_CLIENT_UUID,
                VELES_FRONTEND_CLIENT_ID,
                passwordService.hashPassword(VELES_FRONTEND_PLACEHOLDER_SECRET),
                VELES_FRONTEND_CLIENT_NAME,
                new ArrayList<>(VELES_FRONTEND_REDIRECT_URIS),
                List.of("openid", "profile", "email"),
                List.of("authorization_code", "refresh_token"),
                true,
                OffsetDateTime.now(ZoneOffset.UTC),
                VELES_FRONTEND_CLIENT_DESCRIPTION,
                new ClientOAuthSettings(
                        (int) defaults.getAccessTokenLifetimeSeconds(),
                        (int) defaults.getRefreshTokenLifetimeSeconds(),
                        (int) defaults.getSessionLifetimeSeconds(),
                        defaults.getSessionCookieName(),
                        secure)
        );
        client.tokenEndpointAuthMethod = ClientAuthService.AUTH_METHOD_NONE;
        client.requireMembership = false;
        return client;
    }

    private User createDevUser() {
        return new User(
                DEV_USER_UUID,
                "user",
                passwordService.hashPassword(DEV_USER_PASSWORD),
                "user@example.com",
                List.of("user"),
                true,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
    }

    private User createAdminUser() {
        return new User(
                DEV_ADMIN_UUID,
                ADMIN,
                passwordService.hashPassword(ADMIN),
                "admin@example.com",
                List.of(ADMIN, "user"),
                true,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
    }
}
