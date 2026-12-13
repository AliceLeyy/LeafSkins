package dev.leafskins;

import static dev.leafskins.Failure.require;

import java.io.*;
import java.nio.*;
import java.util.zip.*;

import javax.imageio.ImageIO;
import javax.imageio.stream.*;

/** Strict non-interlaced PNG subset. Never pass arbitrary metadata to the decoder or signer. */
final class SkinPng {
    static final int LIMIT = 131072;

    static byte[] clean(byte[] input) {
        try {
            require(input.length <= LIMIT);
            var bytes = ByteBuffer.wrap(input);
            require(bytes.getLong() == 0x89504e470d0a1a0aL);
            var stripped = new ByteArrayOutputStream();
            stripped.write(input, 0, 8);
            var compressed = new ByteArrayOutputStream();
            int height = 0, row = 0, color = -1, palette = 0;
            boolean end = false, transparency = false, data = false, past = false;
            for (int i = 0; bytes.hasRemaining(); i++) {
                require(i < 256 && !end);
                int offset = bytes.position(), length = bytes.getInt(), type = bytes.getInt();
                require(length >= 0 && length <= bytes.remaining() - 4);
                CRC32 crc = new CRC32();
                crc.update(input, offset + 4, length + 4);
                int start = bytes.position();
                bytes.position(start + length);
                require((int) crc.getValue() == bytes.getInt());
                if (i == 0) require(type == 0x49484452);
                if (data && type != 0x49444154) past = true;
                switch (type) {
                    case 0x49484452 -> { // IHDR
                        require(i == 0 && length == 13 && bytes.getInt(start) == 64);
                        height = bytes.getInt(start + 4);
                        require(height == 32 || height == 64);
                        int depth = input[start + 8];
                        color = input[start + 9];
                        require(
                                depth == 8
                                        || color == 3 && (depth == 1 || depth == 2 || depth == 4));
                        int channels =
                                switch (color) {
                                    case 0, 3 -> 1;
                                    case 2 -> 3;
                                    case 4 -> 2;
                                    case 6 -> 4;
                                    default -> throw new IllegalArgumentException();
                                };
                        row = 1 + 8 * channels * depth;
                        require((input[start + 10] | input[start + 11] | input[start + 12]) == 0);
                    }
                    case 0x504c5445 -> { // PLTE
                        require(
                                !data
                                        && !transparency
                                        && palette == 0
                                        && color != 0
                                        && color != 4
                                        && length > 0
                                        && length <= 768
                                        && length % 3 == 0);
                        palette = length / 3;
                        require(color != 3 || palette <= (1 << input[24]));
                    }
                    case 0x74524e53 -> { // tRNS
                        require(
                                !data
                                        && !transparency
                                        && (color == 3 && length > 0 && length <= palette
                                                || color == 0 && length == 2
                                                || color == 2 && length == 6));
                        transparency = true;
                    }
                    case 0x49444154 -> { // IDAT
                        require(!past && (color != 3 || palette > 0));
                        compressed.write(input, start, length);
                        data = true;
                    }
                    case 0x49454e44 -> {
                        require(data && length == 0);
                        end = true;
                    }
                    default -> {
                        require(
                                (type & 0x20000000) != 0
                                        && type != 0x6163544c
                                        && type != 0x6663544c
                                        && type != 0x66644154);
                        continue;
                    }
                }
                stripped.write(input, offset, length + 12);
            }
            require(end);
            byte[] pixels = new byte[height * row + 1];
            try (var inflater = new Inflater()) {
                inflater.setInput(compressed.toByteArray());
                int n = inflater.inflate(pixels);
                require(n == height * row && inflater.finished() && inflater.getRemaining() == 0);
            }
            for (int i = 0; i < height; i++) require((pixels[i * row] & 255) <= 4);
            try (var stream =
                    new MemoryCacheImageInputStream(
                            new ByteArrayInputStream(stripped.toByteArray()))) {
                var reader = ImageIO.getImageReadersByFormatName("PNG").next();
                try {
                    reader.setInput(stream, true, true);
                    reader.addIIOReadWarningListener((r, m) -> require(false));
                    var image = reader.read(0);
                    var output = new ByteArrayOutputStream();
                    try (var out = new MemoryCacheImageOutputStream(output)) {
                        require(ImageIO.write(image, "PNG", out));
                    }
                    return output.toByteArray();
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | DataFormatException | RuntimeException e) {
            throw new Failure(Failure.Kind.INVALID);
        }
    }
}
