package com.knowledgebase.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);
    private final ObjectMapper mapper;

    public ApiErrors(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    private Map<String, Object> body(HttpServletRequest request, ApiException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", error.code());
        body.put("message", error.getMessage());
        body.put("traceId", request.getAttribute(ApiRequestFilter.TRACE_ID));
        if (error.details() != null) {
            body.put("details", error.details());
        }
        return body;
    }

    public void write(HttpServletRequest request, HttpServletResponse response, ApiException error)
            throws IOException {
        response.setStatus(error.status());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), body(request, error));
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> handle(HttpServletRequest request, ApiException error) {
        return ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_JSON).body(body(request, error));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, Object>> invalidFields(HttpServletRequest request, MethodArgumentNotValidException error) {
        var fields = error.getBindingResult().getFieldErrors().stream()
                .map(field -> Map.of("field", field.getField(), "message", field.getDefaultMessage()))
                .toList();
        return handle(request, new ApiException(400, "VALIDATION_ERROR", "请求参数校验失败。",
                Map.of("fieldErrors", fields)));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> other(HttpServletRequest request, Exception error) {
        if (error instanceof MaxUploadSizeExceededException) {
            return handle(request, ApiException.tooLarge());
        }
        if (error instanceof HttpMediaTypeNotSupportedException) {
            return handle(request, ApiException.unsupported());
        }
        if (error instanceof MethodArgumentTypeMismatchException mismatch) {
            return handle(request, ApiException.invalid(mismatch.getName(), "参数格式不正确。"));
        }
        if (error instanceof HttpMessageNotReadableException || error instanceof MultipartException) {
            return handle(request, new ApiException(400, "VALIDATION_ERROR", "无法解析请求内容。"));
        }
        if (error instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
            int status = response.getStatusCode().value();
            String code = switch (status) {
                case 400 -> "VALIDATION_ERROR";
                case 404 -> "NOT_FOUND";
                case 405 -> "METHOD_NOT_ALLOWED";
                default -> "REQUEST_ERROR";
            };
            var result = handle(request, new ApiException(status, code, "请求无效。"));
            return new ResponseEntity<>(result.getBody(), response.getHeaders(), HttpStatus.valueOf(status));
        }
        log.error("API request failed with {}", error.getClass().getSimpleName());
        return handle(request, new ApiException(500, "INTERNAL_ERROR", "服务暂时无法处理请求。"));
    }
}
