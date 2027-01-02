package com.ecommerce.common.exception;

import com.ecommerce.common.result.Result;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void malformedJsonShouldReturnBadRequest() {
        HttpMessageNotReadableException exception =
                new HttpMessageNotReadableException("Unexpected character '\\\\'", new StubHttpInputMessage());

        ResponseEntity<Result<Void>> response = handler.handleHttpMessageNotReadable(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(400);
        assertThat(response.getBody().getMessage()).isEqualTo("Malformed JSON request body");
    }

    @Test
    void illegalArgumentShouldReturnBadRequest() {
        Result<Void> result = handler.handleIllegalArgument(new IllegalArgumentException("retry batch requires a filter"));

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).isEqualTo("retry batch requires a filter");
    }

    @Test
    void argumentTypeMismatchShouldReturnBadRequestWithoutEchoingInput() {
        var exception = new MethodArgumentTypeMismatchException(
                "private-value", Long.class, "X-Merchant-Id", null, new NumberFormatException("private-value"));

        var response = handler.handleArgumentTypeMismatch(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getCode()).isEqualTo(400);
        assertThat(response.getBody().getMessage()).isEqualTo("Invalid request parameter type");
    }

    @Test
    void errorResponseShouldPreserveStatusAndMessage() {
        var exception = new ResponseStatusException(HttpStatus.NOT_FOUND, "Missing resource");

        var response = handler.handleException(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().getCode()).isEqualTo(404);
        assertThat(response.getBody().getMessage()).isEqualTo(exception.getMessage());
    }

    @Test
    void internalExceptionShouldReturnGenericServerError() {
        var response = handler.handleException(new IllegalStateException("private details"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().getCode()).isEqualTo(500);
        assertThat(response.getBody().getMessage()).isEqualTo("Internal server error");
    }

    private static final class StubHttpInputMessage implements HttpInputMessage {

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public HttpHeaders getHeaders() {
            return HttpHeaders.EMPTY;
        }
    }
}
