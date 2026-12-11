package com.knowledgebase.document;

import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.ApiText;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.web.multipart.MultipartFile;

final class MarkdownImport {
    private MarkdownImport() {}

    static Content read(MultipartFile file, String title) throws IOException {
        String fileName = file.getOriginalFilename();
        String normalizedName = fileName == null ? "" : fileName.replace('\\', '/');
        String basename = normalizedName.substring(normalizedName.lastIndexOf('/') + 1);
        if (!basename.toLowerCase(Locale.ROOT).endsWith(".md")) {
            throw new ApiException(400, "INVALID_FILE_EXTENSION", "文件扩展名须为 .md。");
        }
        if (file.getSize() > ApiText.MARKDOWN_MAX_BYTES) {
            throw ApiException.tooLarge();
        }
        byte[] bytes;
        try (var stream = file.getInputStream()) {
            bytes = stream.readNBytes(ApiText.MARKDOWN_MAX_BYTES + 1);
        }
        if (bytes.length > ApiText.MARKDOWN_MAX_BYTES) {
            throw ApiException.tooLarge();
        }
        String markdown;
        try {
            markdown = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            throw new ApiException(400, "INVALID_FILE_ENCODING", "文件必须使用 UTF-8 编码。");
        }
        if (markdown.startsWith("\uFEFF")) {
            markdown = markdown.substring(1);
        }
        return new Content(title == null ? basename.substring(0, basename.length() - 3) : title, markdown);
    }

    record Content(String title, String markdown) {}
}
