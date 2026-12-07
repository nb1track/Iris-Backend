package com.iris.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Sonderfälle der Bildformate und kaputte Dateien. */
class ImageCleanerFormatTest {

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5, 6, 7, 8})
    void keepsEveryOrientationInBothByteOrders(int orientation) throws Exception {
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            String hex = hex(ImageCleaner.clean(jpegWith(0xE1, exif(order, orientation))).bytes());
            assertThat(hex).contains("01120003000000010" + "00" + orientation + "0000");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 9, 255})
    void normalOrInvalidOrientationNeedsNoExif(int orientation) throws Exception {
        assertThat(text(ImageCleaner.clean(jpegWith(0xE1, exif(ByteOrder.BIG_ENDIAN, orientation))).bytes())).doesNotContain("Exif");
    }

    @Test
    void brokenExifIsDroppedButTheImageSurvives() throws Exception {
        byte[] full = exif(ByteOrder.BIG_ENDIAN, 6);
        byte[] farAway = full.clone();
        farAway[6 + 4] = (byte) 0xFF; // Verzeichnis liegt angeblich ausserhalb
        byte[] withoutTag = full.clone();
        withoutTag[6 + 10] = 0x7F;
        byte[] tooMany = withoutTag.clone();
        tooMany[6 + 8] = 0x7F; // behauptet tausende Einträge
        for (byte[] broken : new byte[][]{Arrays.copyOf(full, 8), farAway, withoutTag, tooMany, Arrays.copyOf(full, 20)}) {
            byte[] clean = ImageCleaner.clean(jpegWith(0xE1, broken)).bytes();
            assertThat(text(clean)).doesNotContain("Exif");
            assertThat(ImageIO.read(new ByteArrayInputStream(clean))).isNotNull();
        }
    }

    @Test
    void colourInformationStaysOtherVendorDataGoes() throws Exception {
        assertThat(cleanText(0xE2, "ICC_PROFILE\0farben")).contains("farben");
        assertThat(cleanText(0xE2, "MPF\0GEHEIM")).doesNotContain("GEHEIM");
        assertThat(cleanText(0xEE, "Adobe\0farbraum")).contains("farbraum");
        assertThat(cleanText(0xEE, "GEHEIM")).doesNotContain("GEHEIM");
        assertThat(cleanText(0xE0, "JFXXGEHEIM")).doesNotContain("GEHEIM");
        for (int marker : new int[]{0xE1, 0xE3, 0xEB, 0xED, 0xEF, 0xFE}) assertThat(cleanText(marker, "GEHEIM")).doesNotContain("GEHEIM");
    }

    @Test
    void progressiveJpegAndRestartMarkers() throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.setOutput(ImageIO.createImageOutputStream(out));
        writer.write(null, new IIOImage(noise(200), null, null), param);
        ((javax.imageio.stream.ImageOutputStream) writer.getOutput()).flush();
        byte[] progressive = out.toByteArray();
        assertThat(ImageCleaner.clean(progressive).bytes()).isEqualTo(progressive);

        // Restart-Marker und gefüllte FF in den Bilddaten gehören zum Bild
        byte[] data = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xFF, (byte) 0xDA, 0, 2, 1, (byte) 0xFF, 0, 2, (byte) 0xFF, (byte) 0xD0, 3,
                (byte) 0xFF, (byte) 0xD7, 4, (byte) 0xFF, (byte) 0xFF, (byte) 0xD9};
        assertThat(hex(ImageCleaner.clean(data).bytes())).isEqualTo("ffd8ffda000201ff0002ffd003ffd704ffffd9");
    }

    @Test
    void transparentPngKeepsItsLook() throws Exception {
        byte[] png = png();
        int afterHeader = 8 + 25;
        for (String keep : new String[]{"tRNS", "gAMA", "sRGB", "iCCP", "pHYs"}) {
            byte[] clean = ImageCleaner.clean(insert(png, afterHeader, chunk(keep, "BLEIBT"))).bytes();
            assertThat(text(clean)).as(keep).contains("BLEIBT");
        }
        for (String drop : new String[]{"tEXt", "iTXt", "zTXt", "eXIf", "tIME", "prVt"}) {
            byte[] clean = ImageCleaner.clean(insert(png, afterHeader, chunk(drop, "GEHEIM"))).bytes();
            assertThat(clean).as(drop).isEqualTo(png);
        }
    }

    @Test
    void lyingLengthsAreRejected() throws Exception {
        byte[] png = png();
        for (int b : new int[]{0x7F, 0xFF}) {
            byte[] bad = png.clone();
            Arrays.fill(bad, 8, 12, (byte) b);
            rejected(bad);
        }
        for (int length : new int[]{0, 1, 0xFFFF}) rejected(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, (byte) (length >> 8), (byte) length, 0, 0});
        rejected(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 2, 0x12, 0x34}); // kein Marker
        for (byte[] almost : new byte[][]{{(byte) 0xFF, 0, 0, 0, 0}, {(byte) 0xFF, (byte) 0xD8, 0, 0, 0}, "RIFF....WEBP".getBytes(), "....ftypheic".getBytes()}) rejected(almost);
    }

    /** Beliebig beschädigte Dateien: entweder ein Bild oder 415, nie ein Absturz oder eine Endlosschleife. */
    @Test
    @Timeout(30)
    void damagedFilesNeverCrash() throws Exception {
        Random random = new Random(42);
        byte[][] originals = {jpegWith(0xE1, exif(ByteOrder.LITTLE_ENDIAN, 6)), jpegWith(0xE1, exif(ByteOrder.BIG_ENDIAN, 6)), png()};
        for (int i = 0; i < 30_000; i++) {
            byte[] damaged = originals[i % 3].clone();
            for (int k = random.nextInt(8); k >= 0; k--) damaged[random.nextInt(Math.min(damaged.length, 200))] = (byte) random.nextInt(256);
            if (i % 2 == 0) damaged = Arrays.copyOf(damaged, random.nextInt(damaged.length + 1));
            try {
                ImageCleaner.clean(damaged);
            } catch (ResponseStatusException e) {
                assertThat(e.getStatusCode().value()).isEqualTo(415);
            }
        }
    }

    private static void rejected(byte[] bytes) {
        assertThatThrownBy(() -> ImageCleaner.clean(bytes)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("415");
    }

    private static String cleanText(int marker, String content) throws Exception {
        return text(ImageCleaner.clean(jpegWith(marker, content.getBytes(StandardCharsets.ISO_8859_1))).bytes());
    }

    private static byte[] exif(ByteOrder order, int orientation) {
        ByteBuffer b = ByteBuffer.allocate(6 + 8 + 2 + 12 + 4).order(order);
        b.put("Exif\0\0".getBytes()).put((order == ByteOrder.LITTLE_ENDIAN ? "II" : "MM").getBytes()).putShort((short) 42).putInt(8);
        b.putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0);
        return b.array();
    }

    private static byte[] jpegWith(int marker, byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(noise(20), "jpg", out);
        byte[] segment = ByteBuffer.allocate(data.length + 4).put((byte) 0xFF).put((byte) marker).putShort((short) (data.length + 2)).put(data).array();
        return insert(out.toByteArray(), 2, segment);
    }

    private static byte[] png() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(noise(20), "png", out);
        return out.toByteArray();
    }

    private static BufferedImage noise(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(1);
        for (int x = 0; x < size; x++) for (int y = 0; y < size; y++) img.setRGB(x, y, r.nextInt());
        return img;
    }

    private static byte[] chunk(String type, String data) {
        byte[] body = (type + data).getBytes();
        CRC32 crc = new CRC32();
        crc.update(body);
        return ByteBuffer.allocate(body.length + 8).putInt(data.length()).put(body).putInt((int) crc.getValue()).array();
    }

    private static byte[] insert(byte[] into, int at, byte[] what) {
        return ByteBuffer.allocate(into.length + what.length).put(into, 0, at).put(what).put(into, at, into.length - at).array();
    }

    private static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }
}
