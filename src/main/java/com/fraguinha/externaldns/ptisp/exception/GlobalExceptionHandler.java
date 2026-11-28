package com.fraguinha.externaldns.ptisp.exception;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    public record ErrorResponse(
            String message,
            int status,
            Instant timestamp) {
    }

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(UnsupportedRecordTypeException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedRecordType(final UnsupportedRecordTypeException ex) {
        GlobalExceptionHandler.log.warn("Rejected request: {}", ex.getMessage());
        return GlobalExceptionHandler.respond(HttpStatus.BAD_REQUEST, ex);
    }

    @ExceptionHandler({ PtispApiException.class, RestClientException.class })
    public ResponseEntity<ErrorResponse> handleUpstreamFailure(final RuntimeException ex) {
        GlobalExceptionHandler.log.error("PTISP request failed", ex);
        return GlobalExceptionHandler.respond(HttpStatus.BAD_GATEWAY, ex);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableRequest(final HttpMessageNotReadableException ex) {
        GlobalExceptionHandler.log.warn("Rejected request: {}", ex.getMessage());
        return GlobalExceptionHandler.respond(HttpStatus.BAD_REQUEST, ex);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleAllExceptions(final Exception ex) {
        if (ex instanceof final org.springframework.web.ErrorResponse error
                && error.getStatusCode().is4xxClientError()) {
            GlobalExceptionHandler.log.warn("Rejected request: {}", ex.getMessage());
            return GlobalExceptionHandler.respond(error.getStatusCode(), ex);
        }
        GlobalExceptionHandler.log.error("Unhandled exception occurred", ex);
        return GlobalExceptionHandler.respond(HttpStatus.INTERNAL_SERVER_ERROR, ex);
    }

    private static ResponseEntity<ErrorResponse> respond(final HttpStatusCode status, final Exception ex) {
        return ResponseEntity.status(status)
                .body(new ErrorResponse(ex.getMessage(), status.value(), Instant.now()));
    }
}
