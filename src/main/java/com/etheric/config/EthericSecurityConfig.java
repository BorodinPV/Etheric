package com.etheric.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "etheric.security")
public interface EthericSecurityConfig {

    /**
     * {@code Strict-Transport-Security} max-age in seconds; {@code 0} disables the header.
     * The header is only sent over HTTPS.
     */
    @WithDefault("0")
    long hstsMaxAgeSeconds();
}
