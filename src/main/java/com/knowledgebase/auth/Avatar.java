package com.knowledgebase.auth;

import com.knowledgebase.shared.ApiException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.web.multipart.MultipartFile;

record Avatar(String mediaType, byte[] bytes) {
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_DIMENSION = 2048;
    private static final int MAX_FRAME_PIXELS = 16 * 1024 * 1024;

    static Avatar read(MultipartFile file) throws IOException {
        if (file.getSize() > MAX_BYTES) {
            throw ApiException.tooLarge();
        }
        byte[] bytes = file.getBytes();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalid();
            }
            ImageReader reader = readers.next();
            try {
                String type = switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
                    case "jpeg" -> "image/jpeg";
                    case "png" -> "image/png";
                    case "webp" -> "image/webp";
                    default -> throw invalid();
                };
                var warned = new AtomicBoolean();
                reader.addIIOReadWarningListener((source, warning) -> warned.set(true));
                boolean webp = type.equals("image/webp");
                if (webp && !validWebpCanvas(bytes)) {
                    throw invalid();
                }
                reader.setInput(input, !webp, true);
                int frames = webp ? reader.getNumImages(true) : 1;
                if (frames < 1) {
                    throw invalid();
                }
                long pixels = 0;
                for (int frame = 0; frame < frames; frame++) {
                    int width = reader.getWidth(frame);
                    int height = reader.getHeight(frame);
                    pixels += (long) width * height;
                    if (!validDimensions(width, height) || pixels > MAX_FRAME_PIXELS) {
                        throw invalid();
                    }
                    var decoded = reader.read(frame);
                    if (warned.get() || decoded == null || !validDimensions(decoded.getWidth(), decoded.getHeight())) {
                        throw invalid();
                    }
                }
                return new Avatar(type, bytes);
            } finally {
                reader.dispose();
            }
        } catch (ApiException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw invalid();
        }
    }

    private static boolean validDimensions(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_DIMENSION && height <= MAX_DIMENSION;
    }

    private static boolean validWebpCanvas(byte[] bytes) {
        // Extended WebP stores the canvas in VP8X. ImageIO reports individual frame sizes for animations.
        if (bytes.length < 16 || bytes[12] != 'V' || bytes[13] != 'P' || bytes[14] != '8' || bytes[15] != 'X') {
            return true;
        }
        return bytes.length >= 30 && validDimensions(1 + littleEndian24(bytes, 24), 1 + littleEndian24(bytes, 27));
    }

    private static int littleEndian24(byte[] bytes, int offset) {
        return Byte.toUnsignedInt(bytes[offset])
                | Byte.toUnsignedInt(bytes[offset + 1]) << 8
                | Byte.toUnsignedInt(bytes[offset + 2]) << 16;
    }

    static ApiException invalid() {
        return new ApiException(400, "INVALID_AVATAR", "头像格式、图片尺寸或动画总像素数不符合要求。");
    }
}
