package com.knowledgebase.shared;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;

public final class ApiText {
    public static final int MARKDOWN_MAX_BYTES = 512 * 1024;

    private ApiText() {}

    public static String title(String value) {
        return label("title", value, 120);
    }

    public static String displayName(String value) {
        return label("displayName", value, 80);
    }

    public static String directoryName(String value) {
        String name = label("name", value, 80);
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            throw ApiException.invalid("name", "目录名称不能包含斜线或反斜线。");
        }
        return name;
    }

    public static byte[] directoryKey(String name) {
        return asciiFold(Normalizer.normalize(name, Normalizer.Form.NFC)).getBytes(StandardCharsets.UTF_8);
    }

    private static String label(String field, String value, int maximum) {
        if (value == null || value.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiException.invalid(field, "名称不能为空或包含控制字符。");
        }
        return bounded(field, value, maximum, false);
    }

    public static String markdown(String value) {
        validUnicode("markdown", value);
        String normalized = value.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.getBytes(StandardCharsets.UTF_8).length > MARKDOWN_MAX_BYTES) {
            throw ApiException.tooLarge();
        }
        return normalized;
    }

    public static String query(String value) {
        return bounded("q", value, 100, false);
    }

    public static String changeNote(String value) {
        if (value == null) {
            return null;
        }
        String note = bounded("changeNote", value, 300, true);
        return note.isEmpty() ? null : note;
    }

    private static String bounded(String field, String value, int maximum, boolean allowEmpty) {
        validUnicode(field, value);
        String trimmed = strip(value);
        if ((!allowEmpty && trimmed.isEmpty()) || trimmed.codePointCount(0, trimmed.length()) > maximum) {
            throw ApiException.invalid(field, "字符数须为 " + (allowEmpty ? 0 : 1) + "–" + maximum + "。");
        }
        return trimmed;
    }

    private static void validUnicode(String field, String value) {
        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value) || value.indexOf('\0') >= 0) {
            throw ApiException.invalid(field, "内容不能为空值或包含无效 Unicode 字符。");
        }
    }

    public static boolean isWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85;
    }

    private static String strip(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isWhitespace(value.codePointAt(start))) {
            start += Character.charCount(value.codePointAt(start));
        }
        while (end > start && isWhitespace(value.codePointBefore(end))) {
            end -= Character.charCount(value.codePointBefore(end));
        }
        return value.substring(start, end);
    }

    public static String asciiFold(String value) {
        char[] characters = value.toCharArray();
        for (int i = 0; i < characters.length; i++) {
            if (characters[i] >= 'A' && characters[i] <= 'Z') {
                characters[i] += 'a' - 'A';
            }
        }
        return new String(characters);
    }
}
