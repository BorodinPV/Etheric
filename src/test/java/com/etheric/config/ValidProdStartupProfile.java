package com.etheric.config;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Map;

import static java.util.Map.entry;

/**
 * Boots the application with the {@code prod} runtime profile and a valid production-like config.
 * The signing key pair is generated into a temporary directory, as production must load its keys
 * from files outside the application.
 */
public class ValidProdStartupProfile implements QuarkusTestProfile {

    private static final Path KEY_DIR = createKeyPair();

    @Override
    public String getConfigProfile() {
        return "prod";
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.ofEntries(
                entry("etheric.production-config.validate-infrastructure", "false"),
                entry("etheric.admin.api-key", "prod-test-secret-key"),
                entry("etheric.jwt.private-key-location", KEY_DIR.resolve("private.pem").toString()),
                entry("etheric.jwt.public-key-location", KEY_DIR.resolve("public.pem").toString()),
                entry("quarkus.http.cors.enabled", "false"),
                entry("quarkus.datasource.devservices.enabled", "false"),
                entry("quarkus.redis.devservices.enabled", "false"),
                entry("quarkus.datasource.username", "etheric"),
                entry("quarkus.datasource.password", "etheric"),
                entry("quarkus.datasource.reactive.url", "postgresql://localhost:5432/etheric"),
                entry("quarkus.datasource.jdbc.url", "jdbc:postgresql://localhost:5432/etheric"),
                entry("quarkus.redis.hosts", "redis://localhost:6379"),
                entry("quarkus.hibernate-orm.database.generation", "none"),
                entry("quarkus.flyway.migrate-at-start", "true"),
                entry("quarkus.flyway.locations", "db/migration"),
                entry("etheric.rate-limit.enabled", "false")
        );
    }

    private static Path createKeyPair() {
        try {
            Path dir = Files.createTempDirectory("etheric-test-keys");
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            writePem(dir.resolve("private.pem"), "PRIVATE KEY", keyPair.getPrivate().getEncoded());
            writePem(dir.resolve("public.pem"), "PUBLIC KEY", keyPair.getPublic().getEncoded());
            return dir;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Failed to generate a test RSA key pair", e);
        }
    }

    private static void writePem(Path target, String label, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der);
        Files.writeString(target, "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n");
    }
}
