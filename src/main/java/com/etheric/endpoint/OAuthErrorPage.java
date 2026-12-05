package com.etheric.endpoint;

import com.etheric.exception.OAuthError;
import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Renders the human-facing error page for authorization requests that must not be redirected
 * back to the client (unknown client, unregistered {@code redirect_uri}).
 */
@ApplicationScoped
public class OAuthErrorPage {

    private final Template error;

    public OAuthErrorPage(@Location("error") Template error) {
        this.error = error;
    }

    public Uni<Response> render(OAuthError oauthError) {
        TemplateInstance template = error.instance()
                .data("error", oauthError.getError())
                .data("description", oauthError.getErrorDescription());
        return Uni.createFrom().item(Response.status(Response.Status.BAD_REQUEST)
                .entity(template.render())
                .type(MediaType.TEXT_HTML)
                .build());
    }
}
