package com.iris.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

/**
 * Entfernt Metadaten (GPS, Gerät, Kommentare) aus JPEG und PNG, ohne das Bild neu zu komprimieren.
 * Alles andere wird mit 415 abgelehnt. Erkannt wird am Inhalt, nicht an der Dateiendung.
 */
final class ImageCleaner {

    record Image(byte[] bytes, String contentType, String extension) {}

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    /** Optionale PNG-Blöcke, die das Aussehen betreffen. */
    private static final Set<String> PNG_KEEP = Set.of(
            "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "pHYs", "bKGD", "acTL", "fcTL", "fdAT");

    private ImageCleaner() {}

    static Image clean(byte[] in) {
        try {
            if (in.length > 3 && u8(in, 0) == 0xFF && u8(in, 1) == 0xD8 && u8(in, 2) == 0xFF) {
                return new Image(cleanJpeg(in), "image/jpeg", ".jpg");
            }
            if (startsWith(in, 0, PNG_SIGNATURE)) {
                return new Image(cleanPng(in), "image/png", ".png");
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            // beschädigte Datei
        }
        throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Only valid JPEG and PNG images are supported.");
    }

    private static byte[] cleanJpeg(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        out.write(in, 0, 2);
        int pos = 2;
        while (true) {
            if (u8(in, pos) != 0xFF) throw new IllegalArgumentException();
            while (u8(in, pos + 1) == 0xFF) pos++;
            int marker = u8(in, pos + 1);
            if (marker == 0xD9) { // Ende; was danach kommt (z.B. Motion-Photo-Video), fällt weg
                out.write(in, pos, 2);
                return out.toByteArray();
            }
            int length = u16(in, pos + 2, false);
            int end = pos + 2 + length;
            if (length < 2 || end > in.length) throw new IllegalArgumentException();

            if (marker == 0xE1 && startsWith(in, pos + 4, ascii("Exif\0\0"))) {
                writeOrientation(out, readOrientation(in, pos + 10, end));
            } else if (keepJpegSegment(in, pos, marker)) {
                out.write(in, pos, 2 + length);
            }
            pos = end;

            if (marker == 0xDA) { // Bilddaten bis zum nächsten echten Marker
                int start = pos;
                while (u8(in, pos) != 0xFF || isInsideScan(u8(in, pos + 1))) pos++;
                out.write(in, start, pos - start);
            }
        }
    }

    private static boolean isInsideScan(int next) {
        return next == 0x00 || next == 0xFF || (next >= 0xD0 && next <= 0xD7);
    }

    private static boolean keepJpegSegment(byte[] in, int pos, int marker) {
        return switch (marker) {
            case 0xE0 -> startsWith(in, pos + 4, ascii("JFIF"));
            case 0xE2 -> startsWith(in, pos + 4, ascii("ICC_PROFILE")); // Farbprofil
            case 0xEE -> startsWith(in, pos + 4, ascii("Adobe")); // Farbraum
            default -> !(marker >= 0xE0 && marker <= 0xEF) && marker != 0xFE;
        };
    }

    /** Ohne die Drehung stünden Handyfotos auf dem Kopf; sie ist das Einzige, was aus EXIF bleibt. */
    private static int readOrientation(byte[] in, int tiff, int end) {
        if (end - tiff < 8) return 1;
        boolean little = in[tiff] == 'I';
        long ifd = u32(in, tiff + 4, little);
        if (ifd + 2 > end - tiff) return 1;
        int start = tiff + (int) ifd;
        int count = u16(in, start, little);
        for (int i = 0, entry = start + 2; i < count && entry + 12 <= end; i++, entry += 12) {
            if (u16(in, entry, little) == 0x0112) {
                int value = u16(in, entry + 8, little);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static void writeOrientation(ByteArrayOutputStream out, int orientation) {
        if (orientation == 1) return;
        out.writeBytes(new byte[]{(byte) 0xFF, (byte) 0xE1, 0, 34, 'E', 'x', 'i', 'f', 0, 0,
                'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1,
                0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0,
                0, 0, 0, 0});
    }

    private static byte[] cleanPng(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        out.writeBytes(PNG_SIGNATURE);
        int pos = PNG_SIGNATURE.length;
        while (true) {
            long end = pos + 12 + u32(in, pos, false);
            if (end > in.length) throw new IllegalArgumentException();
            String type = new String(in, pos + 4, 4, StandardCharsets.ISO_8859_1);
            if (Character.isUpperCase(type.charAt(0)) || PNG_KEEP.contains(type)) {
                out.write(in, pos, (int) end - pos);
            }
            if (type.equals("IEND")) return out.toByteArray();
            pos = (int) end;
        }
    }

    private static boolean startsWith(byte[] in, int pos, byte[] prefix) {
        return pos + prefix.length <= in.length && Arrays.equals(in, pos, pos + prefix.length, prefix, 0, prefix.length);
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static int u8(byte[] in, int pos) {
        return in[pos] & 0xFF;
    }

    private static int u16(byte[] in, int pos, boolean little) {
        return little ? u8(in, pos) | u8(in, pos + 1) << 8 : u8(in, pos) << 8 | u8(in, pos + 1);
    }

    private static long u32(byte[] in, int pos, boolean little) {
        return little ? u16(in, pos, true) | (long) u16(in, pos + 2, true) << 16
                : (long) u16(in, pos, false) << 16 | u16(in, pos + 2, false);
    }
}
