package com.sea.quicklog;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class LogImagesTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static byte[] png() {
        return new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0, 1, 0, 0, 0, 1
        };
    }

    @Test
    public void embedsImageWithoutChangingOtherHtmlBytes() throws Exception {
        File oldDir = temp.newFolder("old images");
        File image = new File(oldDir, "img_1.jpg");
        Files.write(image.toPath(), png());
        String src = image.toURI().toString();
        String html = "<div class=\"ql-entry\">旧日志 &amp; 原文</div>\n"
                + "<img class=\"ql-fl\" src=\"" + src + "\" style=\"width:25%\">";

        String out = LogImages.embedImages(html, requested -> {
            assertEquals(src, requested);
            return png();
        });

        assertTrue(out.contains("<div class=\"ql-entry\">旧日志 &amp; 原文</div>\n"));
        assertTrue(out.contains("class=\"ql-fl\""));
        assertTrue(out.contains("style=\"width:25%\""));
        assertTrue(out.contains(" data-file-src=\"" + src + "\""));
        assertTrue(out.contains(" src=\"data:image/png;base64,"));
        assertFalse(out.contains("<imgsrc"));
        assertFalse(out.contains(" src=\"" + src + "\""));
    }

    @Test
    public void replacingImageUpdatesLegacyPath() {
        String html = "<img src=\"file:///new/img_2.jpg\" data-file-src=\"file:///old/img_1.jpg\">";
        String out = LogImages.embedImages(html, src -> png());
        assertTrue(out.contains("data-file-src=\"file:///new/img_2.jpg\""));
        assertFalse(out.contains("data-file-src=\"file:///old/img_1.jpg\""));
    }

    @Test
    public void missingImageLeavesOriginalHtmlUntouched() {
        String html = "<div>文字保留</div><img src=\"file:///gone/img_1.jpg\" width=\"25%\">";
        assertEquals(html, LogImages.embedImages(html, src -> null));
    }

    @Test
    public void loaderFailureLeavesOriginalHtmlUntouched() {
        String html = "<div>文字保留</div><img src=\"file:///gone/img_1.jpg\">";
        assertEquals(html, LogImages.embedImages(html, src -> {
            throw new IllegalStateException("read failed");
        }));
    }

    @Test
    public void alreadyEmbeddedImageIsNotEncodedAgain() throws Exception {
        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png());
        String html = "<img src=\"" + dataUri + "\" data-file-src=\"file:///old/img_1.jpg\">";
        assertSame(html, LogImages.embedImages(html, src -> {
            throw new AssertionError("data URI 不应再次读取文件");
        }));
    }

    @Test
    public void resolvesLegacyPathByFileNameInCurrentImagesDir() throws Exception {
        File log = temp.newFile("log.html");
        File currentImages = temp.newFolder("images");
        File moved = new File(currentImages, "img_old.jpg");
        Files.write(moved.toPath(), png());

        File resolved = LogImages.resolveFile(
                "file:///data/user/0/com.sea.quicklog/files/images/img_old.jpg",
                log,
                Arrays.asList(currentImages)
        );
        assertEquals(moved.getCanonicalFile(), resolved.getCanonicalFile());
    }

    @Test
    public void resolvesRelativeImageBesideLog() throws Exception {
        File root = temp.newFolder("portable");
        File log = new File(root, "log.html");
        Files.write(log.toPath(), "log".getBytes(StandardCharsets.UTF_8));
        File images = new File(root, "images");
        assertTrue(images.mkdir());
        File image = new File(images, "img_1.jpg");
        Files.write(image.toPath(), png());

        assertEquals(image.getCanonicalFile(), LogImages.resolveFile(
                "images/img_1.jpg", log, Arrays.asList(images)
        ).getCanonicalFile());
    }

    @Test
    public void editorHtmlUsesLightweightFileReferenceWhenAvailable() {
        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png());
        String html = "<img src=\"" + dataUri + "\" data-file-src=\"file:///old/img_1.png\" style=\"width:25%\">";
        String out = LogImages.forEditor(html, src -> src.equals("file:///old/img_1.png"));
        assertTrue(out.contains(" src=\"file:///old/img_1.png\""));
        assertTrue(out.contains("data-file-src=\"file:///old/img_1.png\""));
        assertFalse(out.contains("data:image/png;base64,"));
    }

    @Test
    public void editorHtmlKeepsEmbeddedImageWhenFileIsMissing() {
        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png());
        String html = "<img src=\"" + dataUri + "\" data-file-src=\"file:///gone/img_1.png\">";
        assertEquals(html, LogImages.forEditor(html, src -> false));
    }

    @Test
    public void editorHtmlWithoutLegacyPathStaysEmbedded() {
        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png());
        String html = "<img src=\"" + dataUri + "\">";
        assertEquals(html, LogImages.forEditor(html, src -> true));
    }

    @Test
    public void decodesDataUriAndRejectsBrokenValue() {
        byte[] data = png();
        String uri = "data:image/png;base64," + Base64.getEncoder().encodeToString(data);
        assertArrayEquals(data, LogImages.decodeDataUri(uri));
        assertNull(LogImages.decodeDataUri("data:image/png;base64,!!!!"));
        assertNull(LogImages.decodeDataUri("file:///images/img_1.jpg"));
    }
}
