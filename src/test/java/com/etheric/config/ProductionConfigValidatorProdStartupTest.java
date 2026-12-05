package com.etheric.config;

import com.etheric.service.JwtService;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@QuarkusTest
@TestProfile(ValidProdStartupProfile.class)
class ProductionConfigValidatorProdStartupTest {

    @Inject
    Config config;

    @Inject
    JwtService jwtService;

    @Test
    void prodStartupWithValidConfig_succeeds() {
        assertNotNull(config);
        assertEquals("prod-test-secret-key", config.getValue("etheric.admin.api-key", String.class));
    }

    @Test
    void prodStartup_loadsSigningKeyFromFiles() {
        assertFalse(jwtService.isEphemeral());
        assertFalse(jwtService.isLoadedFromClasspath());
    }
}
