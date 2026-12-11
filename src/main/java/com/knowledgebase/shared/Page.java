package com.knowledgebase.shared;

import java.util.List;

public record Page<T>(List<T> items, int page, int size, long total) {
    public record Request(int page, int size) {
        public Request {
            if (page < 1) {
                throw ApiException.invalid("page", "页码至少为 1。");
            }
            if (size < 1 || size > 100) {
                throw ApiException.invalid("size", "每页条数须为 1–100。");
            }
        }

        public long offset() {
            return (page - 1L) * size;
        }

        public <T> Page<T> result(List<T> items, long total) {
            return new Page<>(items, page, size, total);
        }
    }
}
