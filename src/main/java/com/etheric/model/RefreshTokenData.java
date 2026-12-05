package com.etheric.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@RegisterForReflection
public class RefreshTokenData {

    @JsonProperty("user_id")
    private String userId;

    @JsonProperty("client_id")
    private String clientId;

    private List<String> scopes;

    /** Issue time in epoch milliseconds; compared against per-user token revocation. */
    @JsonProperty("issued_at")
    private long issuedAt;

    public RefreshTokenData(String userId, String clientId, List<String> scopes) {
        this(userId, clientId, scopes, System.currentTimeMillis());
    }
}
