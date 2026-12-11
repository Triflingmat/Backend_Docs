package com.knowledgebase.shared;

import java.util.List;
import java.util.Map;

public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String, Object> details;

    public ApiException(int status, String code, String message) {
        this(status, code, message, null);
    }

    public ApiException(int status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public int status() { return status; }
    public String code() { return code; }
    public Map<String, Object> details() { return details; }

    public static ApiException invalid(String field, String message) {
        return new ApiException(400, "VALIDATION_ERROR", "请求参数校验失败。",
                Map.of("fieldErrors", List.of(Map.of("field", field, "message", message))));
    }

    public static ApiException tooLarge() {
        return new ApiException(413, "PAYLOAD_TOO_LARGE", "请求或内容超过大小限制。");
    }

    public static ApiException unsupported() {
        return new ApiException(415, "UNSUPPORTED_MEDIA_TYPE", "请求的 Content-Type 不受支持。");
    }
}
