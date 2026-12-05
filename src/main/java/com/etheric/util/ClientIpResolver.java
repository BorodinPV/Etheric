package com.etheric.util;

import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.net.SocketAddress;

/**
 * Resolves the client IP from the connection's remote address.
 * <p>
 * Behind a reverse proxy enable {@code quarkus.http.proxy.proxy-address-forwarding} so that the
 * remote address already reflects the forwarded client. The raw {@code X-Forwarded-For} header is
 * deliberately never read here: clients can forge it, which would make rate limiting and audit
 * logs trivially bypassable or poisoned.
 */
public final class ClientIpResolver {

    public static final String UNKNOWN = "unknown";

    private ClientIpResolver() {
    }

    public static String resolve(HttpServerRequest request) {
        if (request == null) {
            return UNKNOWN;
        }
        SocketAddress address = request.remoteAddress();
        if (address == null) {
            return UNKNOWN;
        }
        String ip = address.hostAddress() != null ? address.hostAddress() : address.host();
        return ip == null || ip.isBlank() ? UNKNOWN : ip;
    }
}
