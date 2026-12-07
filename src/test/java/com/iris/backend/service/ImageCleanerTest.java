package com.iris.backend.service;

import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ImageCleanerTest {

    @Test
    void jpegLosesMetadataButKeepsPixelsAndOrientation() throws Exception {
        byte[] original = image("jpg");
        // EXIF (little endian) mit Drehung 6 und GPS, XMP, Kommentar, angehängtes Video
        byte[] exif = concat("Exif\0\0II*\0".getBytes(), new byte[]{8, 0, 0, 0, 1, 0, 0x12, 1, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0, 0, 0, 0, 0}, "GEHEIM".getBytes());
        byte[] dirty = concat(Arrays.copyOf(original, 2), segment(0xE1, exif), segment(0xE1, "http://ns.adobe.com/xap GEHEIM".getBytes()),
                segment(0xED, "GEHEIM".getBytes()), segment(0xFE, "GEHEIM".getBytes()),
                Arrays.copyOfRange(original, 2, original.length), "GEHEIM".getBytes());

        ImageCleaner.Image clean = ImageCleaner.clean(dirty);

        assertThat(clean.contentType()).isEqualTo("image/jpeg");
        assertThat(text(clean.bytes())).doesNotContain("GEHEIM");
        assertThat(HexFormat.of().formatHex(clean.bytes())).contains("0112000300000001" + "0006");
        assertSamePixels(original, clean.bytes());
        assertThat(ImageCleaner.clean(clean.bytes()).bytes()).isEqualTo(clean.bytes());
    }

    @Test
    void pngLosesMetadataButKeepsPixels() throws Exception {
        byte[] original = image("png");
        int afterHeader = 8 + 25;
        byte[] dirty = concat(Arrays.copyOf(original, afterHeader), chunk("eXIf", "GEHEIM"), chunk("tEXt", "GEHEIM"),
                Arrays.copyOfRange(original, afterHeader, original.length), "GEHEIM".getBytes());
        ImageCleaner.Image clean = ImageCleaner.clean(dirty);
        assertThat(clean.contentType()).isEqualTo("image/png");
        assertThat(text(clean.bytes())).doesNotContain("GEHEIM");
        assertSamePixels(original, clean.bytes());
    }

    @Test
    void rejectsEverythingElse() throws Exception {
        byte[] jpg = image("jpg"), png = image("png");
        for (byte[] bad : new byte[][]{{}, {1}, "<html>".getBytes(), "GIF89a".getBytes(),
                Arrays.copyOf(jpg, jpg.length / 2), Arrays.copyOf(png, png.length / 2), {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}}) {
            assertThatThrownBy(() -> ImageCleaner.clean(bad)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("415");
        }
    }

    @Test
    void uploadStoresTheCleanImageWithoutTheOriginalName() throws Exception {
        Storage storage = mock(Storage.class);
        byte[] png = image("png");
        String name = new GcsStorageService(storage, "photos", "profiles")
                .uploadPhoto(new MockMultipartFile("file", "Ferien privat.html", "text/html", concat(png, "GEHEIM".getBytes())));
        ArgumentCaptor<BlobInfo> info = ArgumentCaptor.forClass(BlobInfo.class);
        verify(storage).create(info.capture(), aryEqPng(png));
        assertThat(info.getValue().getContentType()).isEqualTo("image/png");
        assertThat(name).isEqualTo(info.getValue().getName()).endsWith(".png").doesNotContain("Ferien");
    }

    @Test
    void profileImagesAreCleanedToo() throws Exception {
        Storage storage = mock(Storage.class);
        byte[] png = image("png");
        new GcsStorageService(storage, "photos", "profiles").uploadProfileImage(concat(png, "GEHEIM".getBytes()));
        ArgumentCaptor<BlobInfo> info = ArgumentCaptor.forClass(BlobInfo.class);
        verify(storage).create(info.capture(), aryEqPng(png));
        assertThat(info.getValue().getBucket()).isEqualTo("profiles");
    }

    private static byte[] aryEqPng(byte[] png) {
        return argThat(b -> Arrays.equals(b, png));
    }

    private static byte[] image(String format) throws Exception {
        BufferedImage img = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 40; x++) for (int y = 0; y < 30; y++) img.setRGB(x, y, x * y * 7919);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    private static void assertSamePixels(byte[] a, byte[] b) throws Exception {
        BufferedImage x = ImageIO.read(new ByteArrayInputStream(a)), y = ImageIO.read(new ByteArrayInputStream(b));
        assertThat(y.getRGB(0, 0, 40, 30, null, 0, 40)).isEqualTo(x.getRGB(0, 0, 40, 30, null, 0, 40));
    }

    private static byte[] segment(int marker, byte[] data) {
        return concat(new byte[]{(byte) 0xFF, (byte) marker, 0, (byte) (data.length + 2)}, data);
    }

    private static byte[] chunk(String type, String data) {
        byte[] body = (type + data).getBytes();
        CRC32 crc = new CRC32();
        crc.update(body);
        return ByteBuffer.allocate(body.length + 8).putInt(data.length()).put(body).putInt((int) crc.getValue()).array();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }
}
