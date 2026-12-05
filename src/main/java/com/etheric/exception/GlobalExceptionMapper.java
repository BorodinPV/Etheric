package com.etheric.exception;

import com.etheric.model.ErrorResponse;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;

import java.util.Map;

/**
 * Fallback mapper for unexpected server errors. Framework-level client errors (unknown route,
 * unsupported method, malformed request) keep their own 4xx status instead of becoming a 500.
 */
@Provider
public class GlobalExceptionMapper implements ExceptionMapper<Exception> {

    private static final Logger LOG = Logger.getLogger(GlobalExceptionMapper.class);

    private static final Map<Integer, String> CLIENT_ERROR_CODES = Map.of(
            404, "not_found",
            405, "method_not_allowed",
            406, "not_acceptable",
            415, "unsupported_media_type");

    @Override
    public Response toResponse(Exception exception) {
        if (exception instanceof WebApplicationException wae) {
            int status = wae.getResponse().getStatus();
            if (status < 500) {
                LOG.debugf("Request rejected with HTTP %d: %s", status, wae.getMessage());
                return Response.status(status)
                        .type(MediaType.APPLICATION_JSON_TYPE)
                        .entity(new ErrorResponse(
                                CLIENT_ERROR_CODES.getOrDefault(status, OAuthError.INVALID_REQUEST.getError()),
                                wae.getResponse().getStatusInfo().getReasonPhrase()))
                        .build();
            }
        }

        LOG.error("Unexpected error occurred", exception);

        ErrorResponse errorResponse = new ErrorResponse(
                OAuthError.SERVER_ERROR.getError(),
                OAuthError.SERVER_ERROR.getErrorDescription()
        );

        return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                .entity(errorResponse)
                .build();
    }
}
