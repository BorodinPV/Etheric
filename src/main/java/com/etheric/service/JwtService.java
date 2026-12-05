package com.etheric.service;

import com.etheric.config.EthericTtlConfig;
import com.etheric.model.JwkKey;
import com.etheric.model.JwksResponse;
import io.smallrye.jwt.algorithm.SignatureAlgorithm;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.jwt.auth.principal.ParseException;
import io.smallrye.jwt.build.Jwt;
import io.smallrye.jwt.build.JwtClaimsBuilder;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.jwt.Claims;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * JWT signing, verification, and JWKS exposure.
 */
@ApplicationScoped
public class JwtService {

    private static final Logger LOG = Logger.getLogger(JwtService.class);

    private final JWTParser jwtParser;
    private final EthericTtlConfig ttlConfig;

    @Inject
    public JwtService(JWTParser jwtParser, EthericTtlConfig ttlConfig) {
        this.jwtParser = jwtParser;
        this.ttlConfig = ttlConfig;
    }

    private RSAPublicKey publicKey;
    private RSAPrivateKey privateKey;
    private String keyId;
    private SignatureAlgorithm signatureAlgorithm;
    private boolean ephemeral;
    private boolean loadedFromClasspath;

    @PostConstruct
    public void init() {
        signatureAlgorithm = resolveSignatureAlgorithm(ttlConfig.algorithm());

        Optional<String> privateLoc = ttlConfig.privateKeyLocation();
        Optional<String> publicLoc = ttlConfig.publicKeyLocation();

        if (privateLoc.isPresent() && publicLoc.isPresent()) {
            KeySource source = new KeySource();
            try {
                RSAPrivateKey loadedPrivate = loadPrivateKey(privateLoc.get(), source);
                RSAPublicKey loadedPublic = loadPublicKey(publicLoc.get(), source);
                if (loadedPrivate != null && loadedPublic != null) {
                    requireMatchingPair(loadedPrivate, loadedPublic);
                    privateKey = loadedPrivate;
                    publicKey = loadedPublic;
                    keyId = deriveKeyId(publicKey);
                    loadedFromClasspath = source.fromClasspath;
                    LOG.infof("RSA key pair loaded from PEM (kid=%s, source=%s)",
                            keyId, source.fromClasspath ? "classpath" : "file system");
                    return;
                }
                LOG.warnf("Configured RSA key pair not found at %s / %s", privateLoc.get(), publicLoc.get());
            } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
                LOG.warnf("Failed to load RSA keys from PEM: %s", e.getMessage());
            }
        }

        if (!ttlConfig.allowEphemeralKeys()) {
            throw new IllegalStateException("RSA key pair for JWT signing is not configured. Point "
                    + "etheric.jwt.private-key-location / etheric.jwt.public-key-location "
                    + "(ETHERIC_JWT_PRIVATE_KEY_LOCATION / ETHERIC_JWT_PUBLIC_KEY_LOCATION) to PEM files "
                    + "kept outside the repository and the application jar.");
        }
        generateEphemeralKeys();
    }

    /** Fails fast when the configured public key does not belong to the configured private key. */
    private void requireMatchingPair(RSAPrivateKey loadedPrivate, RSAPublicKey loadedPublic) {
        long now = System.currentTimeMillis() / 1000;
        try {
            String probe = Jwt.issuer(ttlConfig.issuer())
                    .subject("key-pair-check")
                    .issuedAt(now)
                    .expiresAt(now + 60)
                    .jws().algorithm(signatureAlgorithm)
                    .sign(loadedPrivate);
            jwtParser.verify(probe, loadedPublic);
        } catch (ParseException | RuntimeException e) {
            throw new IllegalStateException(
                    "etheric.jwt.public-key-location does not match etheric.jwt.private-key-location", e);
        }
    }

    private SignatureAlgorithm resolveSignatureAlgorithm(String algorithm) {
        if (algorithm == null || algorithm.isBlank()) {
            throw new IllegalStateException("etheric.jwt.algorithm must not be blank");
        }
        try {
            return SignatureAlgorithm.valueOf(algorithm.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "Unsupported JWT algorithm: " + algorithm + ". Supported values: "
                            + java.util.Arrays.toString(SignatureAlgorithm.values()),
                    e);
        }
    }

    private void generateEphemeralKeys() {
        ephemeral = true;
        LOG.warn("Using a throwaway RSA key pair for JWT signing (dev/test only; tokens do not survive a restart)");
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            KeyPair keyPair = keyPairGenerator.generateKeyPair();
            publicKey = (RSAPublicKey) keyPair.getPublic();
            privateKey = (RSAPrivateKey) keyPair.getPrivate();
            keyId = deriveKeyId(publicKey);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to generate RSA key pair", e);
        }
    }

    private String deriveKeyId(RSAPublicKey key) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(key.getModulus().toByteArray());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, 16));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private RSAPrivateKey loadPrivateKey(String location, KeySource source)
            throws IOException, GeneralSecurityException {
        try (InputStream is = openKeyStream(location, source)) {
            if (is == null) {
                return null;
            }
            byte[] der = readPemBytes(is);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            return (RSAPrivateKey) keyFactory.generatePrivate(new PKCS8EncodedKeySpec(der));
        }
    }

    private RSAPublicKey loadPublicKey(String location, KeySource source)
            throws IOException, GeneralSecurityException {
        try (InputStream is = openKeyStream(location, source)) {
            if (is == null) {
                return null;
            }
            byte[] der = readPemBytes(is);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            return (RSAPublicKey) keyFactory.generatePublic(new X509EncodedKeySpec(der));
        }
    }

    private InputStream openKeyStream(String location, KeySource source) throws IOException {
        String path = location.startsWith("classpath:") ? location.substring("classpath:".length()) : location;
        InputStream classpathStream = getClass().getClassLoader().getResourceAsStream(path);
        if (classpathStream != null) {
            source.fromClasspath = true;
            return classpathStream;
        }
        Path filePath = Path.of(path);
        if (Files.exists(filePath)) {
            return Files.newInputStream(filePath);
        }
        return null;
    }

    /** Tracks where the configured PEM files were read from (classpath or file system). */
    private static final class KeySource {
        private boolean fromClasspath;
    }

    private byte[] readPemBytes(InputStream is) throws IOException {
        String pem = new String(is.readAllBytes(), StandardCharsets.US_ASCII);
        String base64 = pem
                .replaceAll("-----BEGIN[^-]+-----", "")
                .replaceAll("-----END[^-]+-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }

    public String generateAccessToken(String userId, List<String> roles, List<String> scopes) {
        return generateAccessToken(userId, roles, scopes, ttlConfig.accessTokenLifetime());
    }

    public String generateAccessToken(String userId, List<String> roles, List<String> scopes, long lifetimeSeconds) {
        return generateAccessToken(userId, roles, scopes, lifetimeSeconds, null, null);
    }

    public String generateAccessToken(String userId, List<String> roles, List<String> scopes, long lifetimeSeconds,
                                      String email, String username) {
        long now = System.currentTimeMillis() / 1000;

        JwtClaimsBuilder builder = Jwt.issuer(ttlConfig.issuer())
                .claim(Claims.sub, userId)
                .claim(Claims.groups, roles)
                .claim("scopes", scopes)
                .issuedAt(now)
                .expiresAt(now + lifetimeSeconds);
        applyOidcProfileClaims(builder, scopes, email, username);
        return builder.jws().algorithm(signatureAlgorithm)
                .keyId(keyId)
                .sign(privateKey);
    }

    public String generateRefreshToken(String userId, List<String> roles, List<String> scopes) {
        return generateRefreshToken(userId, roles, scopes, ttlConfig.refreshTokenLifetime());
    }

    public String generateRefreshToken(String userId, List<String> roles, List<String> scopes, long lifetimeSeconds) {
        long now = System.currentTimeMillis() / 1000;

        return Jwt.issuer(ttlConfig.issuer())
                .claim(Claims.sub, userId)
                .claim(Claims.groups, roles)
                .claim("scopes", scopes)
                .claim("token_type", "refresh")
                .issuedAt(now)
                .expiresAt(now + lifetimeSeconds)
                .jws().algorithm(signatureAlgorithm)
                .keyId(keyId)
                .sign(privateKey);
    }

    public String generateIdToken(String userId, String clientId, String nonce,
                                  List<String> scopes, String email, String username) {
        return generateIdToken(userId, clientId, nonce, scopes, email, username, ttlConfig.accessTokenLifetime());
    }

    public String generateIdToken(String userId, String clientId, String nonce,
                                  List<String> scopes, String email, String username, long lifetimeSeconds) {
        long now = System.currentTimeMillis() / 1000;

        JwtClaimsBuilder builder = Jwt.issuer(ttlConfig.issuer())
                .subject(userId)
                .audience(clientId)
                .issuedAt(now)
                .expiresAt(now + lifetimeSeconds)
                .claim("auth_time", now);

        if (nonce != null && !nonce.isBlank()) {
            builder.claim("nonce", nonce);
        }
        applyOidcProfileClaims(builder, scopes, email, username);

        return builder.jws().algorithm(signatureAlgorithm)
                .keyId(keyId)
                .sign(privateKey);
    }

    private static void applyOidcProfileClaims(JwtClaimsBuilder builder, List<String> scopes,
                                       String email, String username) {
        if (scopes == null) {
            return;
        }
        if (scopes.contains("email") && email != null) {
            builder.claim("email", email);
            // Etheric never verifies e-mail addresses, so the claim must not assert otherwise.
            builder.claim("email_verified", false);
        }
        if (scopes.contains("profile") && username != null) {
            builder.claim("preferred_username", username);
            builder.claim("name", username);
        }
    }

    public String generateAuthorizationCode() {
        return java.util.UUID.randomUUID().toString();
    }

    public boolean verifyToken(String token) {
        try {
            JsonWebToken jwt = jwtParser.verify(token, publicKey);
            return jwt != null && !isTokenExpired(jwt);
        } catch (ParseException e) {
            LOG.warnf("Token verification failed: %s", e.getMessage());
            return false;
        }
    }

    /**
     * Verifies and parses a JWT, returning empty when verification fails.
     *
     * @param token raw JWT string
     * @return parsed token or empty when invalid
     */
    public Optional<JsonWebToken> parseToken(String token) {
        try {
            return Optional.of(jwtParser.verify(token, publicKey));
        } catch (ParseException e) {
            LOG.warnf("Token parsing failed: %s", e.getMessage());
            return Optional.empty();
        }
    }

    private boolean isTokenExpired(JsonWebToken jwt) {
        Long exp = jwt.getClaim("exp");
        if (exp == null) {
            return false;
        }
        return exp * 1000 < System.currentTimeMillis();
    }

    public JwksResponse getJwks() {
        JwkKey jwkKey = new JwkKey(
                "RSA",
                keyId,
                "sig",
                signatureAlgorithm.name(),
                Base64.getUrlEncoder().withoutPadding().encodeToString(publicKey.getModulus().toByteArray()),
                Base64.getUrlEncoder().withoutPadding().encodeToString(publicKey.getPublicExponent().toByteArray())
        );
        return new JwksResponse(List.of(jwkKey));
    }

    public RSAPublicKey getPublicKey() {
        return publicKey;
    }

    public String getKeyId() {
        return keyId;
    }

    public String getIssuer() {
        return ttlConfig.issuer();
    }

    /** True when no PEM files were found and a random process-local key pair is in use. */
    public boolean isEphemeral() {
        return ephemeral;
    }

    /** True when the signing key was read from the classpath, i.e. it is packaged with the application. */
    public boolean isLoadedFromClasspath() {
        return loadedFromClasspath;
    }
}
