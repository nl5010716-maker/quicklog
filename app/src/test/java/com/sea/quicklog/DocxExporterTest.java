package com.sea.quicklog;

import org.junit.Test;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * DocxExporter 的 JVM 单元测试：验证 zip 结构、OOXML 良构、
 * 颜色/背景/字号/加粗等样式映射，以及灰色时间戳的还原。
 */
public class DocxExporterTest {

    private static String entryOf(byte[] docx, String name) throws Exception {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.getName().equals(name)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = zin.read(buf)) > 0) out.write(buf, 0, n);
                    return new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    private static Map<String, String> allEntries(byte[] docx) throws Exception {
        Map<String, String> map = new HashMap<>();
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = zin.read(buf)) > 0) out.write(buf, 0, n);
                map.put(e.getName(), new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    private static void assertWellFormed(String xml) throws Exception {
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader(xml)));
    }

    @Test
    public void testPackageStructure() throws Exception {
        byte[] docx = DocxExporter.export("<div>hello</div>");
        Map<String, String> entries = allEntries(docx);
        assertNotNull(entries.get("[Content_Types].xml"));
        assertNotNull(entries.get("_rels/.rels"));
        assertNotNull(entries.get("word/document.xml"));
        assertNotNull(entries.get("word/_rels/document.xml.rels"));
        assertNotNull(entries.get("word/styles.xml"));
        assertTrue(entries.get("word/document.xml").contains("hello"));
        assertWellFormed(entries.get("word/document.xml"));
        assertWellFormed(entries.get("[Content_Types].xml"));
        assertWellFormed(entries.get("word/styles.xml"));
        assertWellFormed(entries.get("_rels/.rels"));
    }

    @Test
    public void testColorAndBoldMapping() throws Exception {
        // 模拟编辑器输出：foreColor 走 styleWithCSS → span style rgb()
        String html = "<div><span style=\"color: rgb(255, 0, 0);\"><b>红色加粗</b></span>"
                + "<font size=\"5\">大字</font></div>";
        String doc = entryOf(DocxExporter.export(html), "word/document.xml");
        assertNotNull(doc);
        assertTrue(doc.contains("w:color w:val=\"FF0000\""));
        assertTrue(doc.contains("<w:b/>"));
        assertTrue(doc.contains("w:sz w:val=\"36\"")); // size 5 → 18pt → 36 半磅
        assertTrue(doc.contains("红色加粗"));
        assertTrue(doc.contains("大字"));
    }

    @Test
    public void testGrayTimestamp() throws Exception {
        // 「新开一条」插入的灰色时间戳块
        String html = "<div>第一条内容</div>"
                + "<div><br></div>"
                + "<div><span style=\"color: rgb(158, 158, 158);\">[Mon 2026-09-14 10:53:23]</span><br></div>"
                + "<div><br></div>";
        String doc = entryOf(DocxExporter.export(html), "word/document.xml");
        assertTrue(doc.contains("w:color w:val=\"9E9E9E\""));
        assertTrue(doc.contains("[Mon 2026-09-14 10:53:23]"));
        assertTrue(doc.contains("第一条内容"));
        // 空行保留：4 个 div → 4 个段落
        assertEquals(4, doc.split("<w:p>", -1).length - 1);

        // 时间戳后的黑色锚点（零宽空格 \u200B）不应出现在导出结果中
        String anchorHtml = "<div><span style=\"color: rgb(158, 158, 158);\">[Mon 2026-09-14 10:53:23]</span>"
                + "&nbsp;<span style=\"color: rgb(26, 26, 26);\">\u200B</span>正文开始</div>";
        String doc2 = entryOf(DocxExporter.export(anchorHtml), "word/document.xml");
        assertFalse(doc2.contains("\u200B"));
        assertTrue(doc2.contains("正文开始"));
    }

    @Test
    public void testBackgroundColorHighlight() throws Exception {
        // backColor 走 hiliteColor → span background-color
        String html = "<div><span style=\"background-color: rgb(255, 255, 0);\">黄底文字</span>"
                + "<span style=\"color:#1A1A1A;background-color:#C8E6C9;\">浅绿底</span></div>";
        String doc = entryOf(DocxExporter.export(html), "word/document.xml");
        assertTrue(doc.contains("w:fill=\"FFFF00\""));
        assertTrue(doc.contains("w:fill=\"C8E6C9\""));
        assertTrue(doc.contains("黄底文字"));
    }

    @Test
    public void testUnderlineStrikeItalic() throws Exception {
        String html = "<div><u>下划线</u><s>删除线</s><i>斜体</i></div>";
        String doc = entryOf(DocxExporter.export(html), "word/document.xml");
        assertTrue(doc.contains("<w:u w:val=\"single\"/>"));
        assertTrue(doc.contains("<w:strike/>"));
        assertTrue(doc.contains("<w:i/>"));
    }

    @Test
    public void testEmptyAndPlainInput() throws Exception {
        byte[] empty = DocxExporter.export("");
        String doc = entryOf(empty, "word/document.xml");
        assertNotNull(doc);
        assertTrue(doc.contains("<w:body>"));

        byte[] plain = DocxExporter.export("纯文本没有标签");
        String doc2 = entryOf(plain, "word/document.xml");
        assertTrue(doc2.contains("纯文本没有标签"));
    }

    @Test
    public void testEntryContainerNestedBlocksBecomeBreaks() throws Exception {
        // v2.0 条目容器：一个 div.ql-entry 里嵌套的回车换行 div 应导出为同段内换行
        String html = "<div class=\"ql-entry\"><span style=\"color:#9E9E9E\">[Fri 2026-10-09 20:00:00]</span>"
                + "<div>第一行</div><div>第二行</div></div>"
                + "<hr class=\"ql-div\">"
                + "<div class=\"ql-entry\"><span>下一条</span></div>";
        String doc = entryOf(DocxExporter.export(html), "word/document.xml");
        assertTrue(doc.contains("[Fri 2026-10-09 20:00:00]"));
        assertTrue(doc.contains("第一行"));
        assertTrue(doc.contains("第二行"));
        assertTrue(doc.contains("下一条"));
        // 嵌套 div → <w:br/> 换行；hr → 空段落（不产生乱码标签）
        assertTrue(doc.contains("<w:br/>"));
        assertFalse(doc.contains("ql-entry"));
        assertFalse(doc.contains("ql-div"));
    }

    // ---------- 图片 ----------

    /** 只造一个能被 readImageSize 认出的 JPEG 头（SOI + SOF0 + EOI） */
    private static byte[] fakeJpeg(int w, int h) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xC0);
        out.write(0x00);
        out.write(0x11); // 段长 17
        out.write(0x08); // 精度
        out.write((h >> 8) & 0xFF);
        out.write(h & 0xFF);
        out.write((w >> 8) & 0xFF);
        out.write(w & 0xFF);
        out.write(0x03); // 分量数
        for (int i = 0; i < 9; i++) out.write(0x00);
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    /** 只造一个能被 readImageSize 认出的 PNG 头（签名 + IHDR） */
    private static byte[] fakePng(int w, int h) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        out.write(new byte[] {0, 0, 0, 13});
        out.write("IHDR".getBytes(StandardCharsets.US_ASCII));
        out.write(new byte[] {(byte) (w >> 24), (byte) (w >> 16), (byte) (w >> 8), (byte) w});
        out.write(new byte[] {(byte) (h >> 24), (byte) (h >> 16), (byte) (h >> 8), (byte) h});
        out.write(new byte[] {8, 6, 0, 0, 0});
        return out.toByteArray();
    }

    private static int countOf(String haystack, String needle) {
        int count = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            count++;
            i += needle.length();
        }
        return count;
    }

    @Test
    public void testReadImageSize() throws Exception {
        assertArrayEquals(new int[] {400, 300}, DocxExporter.readImageSize(fakeJpeg(400, 300)));
        assertArrayEquals(new int[] {120, 80}, DocxExporter.readImageSize(fakePng(120, 80)));
        assertNull(DocxExporter.readImageSize("not an image".getBytes(StandardCharsets.UTF_8)));
        assertNull(DocxExporter.readImageSize(new byte[0]));
    }

    @Test
    public void testExportEmbedsJpeg() throws Exception {
        byte[] jpeg = fakeJpeg(400, 300);
        String html = "<div>看图</div>"
                + "<div><img src=\"file:///data/img1.jpg\" style=\"width:50%\""
                + " data-ow=\"400\" data-oh=\"300\"></div>";
        byte[] docx = DocxExporter.export(html, src -> src.endsWith("img1.jpg") ? jpeg : null);
        Map<String, String> entries = allEntries(docx);

        assertNotNull(entries.get("word/media/image1.jpeg"));
        assertTrue(entries.get("word/document.xml").contains("看图"));
        assertTrue(entries.get("word/document.xml").contains("<w:drawing>"));
        assertTrue(entries.get("word/document.xml").contains("<wp:extent"));
        assertTrue(entries.get("word/document.xml").contains("r:embed=\"rId2\""));
        assertTrue(entries.get("word/_rels/document.xml.rels").contains("media/image1.jpeg"));
        assertTrue(entries.get("[Content_Types].xml").contains("image/jpeg"));
        // style="width:50%" → 正文宽的一半
        assertTrue(entries.get("word/document.xml")
                .contains("cx=\"" + (9506L * 635L * 50 / 100) + "\""));
        assertWellFormed(entries.get("word/document.xml"));
        assertWellFormed(entries.get("word/_rels/document.xml.rels"));
        assertWellFormed(entries.get("[Content_Types].xml"));
    }

    @Test
    public void testExportEmbedsPng() throws Exception {
        byte[] png = fakePng(200, 100);
        String html = "<div><img src=\"file:///p.png\" style=\"width:100%\"></div>";
        Map<String, String> entries = allEntries(DocxExporter.export(html, src -> png));
        assertNotNull(entries.get("word/media/image1.png"));
        assertTrue(entries.get("[Content_Types].xml").contains("image/png"));
        assertTrue(entries.get("word/document.xml").contains("<w:drawing>"));
    }

    @Test
    public void testExportEmbedsDataUriWithoutProvider() throws Exception {
        byte[] jpeg = fakeJpeg(320, 240);
        String dataUri = "data:image/jpeg;base64,"
                + Base64.getEncoder().encodeToString(jpeg);
        String html = "<div>便携日志</div><div><img src=\"" + dataUri
                + "\" style=\"width:50%\" data-file-src=\"file:///old/images/img1.jpg\"></div>";
        Map<String, String> entries = allEntries(DocxExporter.export(html));

        assertNotNull(entries.get("word/media/image1.jpeg"));
        assertTrue(entries.get("word/document.xml").contains("便携日志"));
        assertTrue(entries.get("word/document.xml").contains("<w:drawing>"));
        assertTrue(entries.get("word/_rels/document.xml.rels").contains("media/image1.jpeg"));
    }

    @Test
    public void testSameImagePackedOnce() throws Exception {
        byte[] jpeg = fakeJpeg(10, 10);
        String html = "<div><img src=\"a.jpg\"></div><div><img src=\"a.jpg\"></div>";
        Map<String, String> entries = allEntries(DocxExporter.export(html, src -> jpeg));
        assertNotNull(entries.get("word/media/image1.jpeg"));
        assertNull(entries.get("word/media/image2.jpeg"));
        assertEquals(2, countOf(entries.get("word/document.xml"), "<w:drawing>"));
    }

    @Test
    public void testImageSkippedWhenUnavailable() throws Exception {
        // 没有 provider（或图片读不到）时正文照常导出，只是丢掉图
        String html = "<div><img src=\"file:///gone.jpg\" style=\"width:50%\"></div><div>文字还在</div>";
        Map<String, String> noProvider = allEntries(DocxExporter.export(html));
        assertTrue(noProvider.get("word/document.xml").contains("文字还在"));
        assertFalse(noProvider.get("word/document.xml").contains("<w:drawing>"));
        assertNull(noProvider.get("word/media/image1.jpeg"));

        Map<String, String> missing = allEntries(DocxExporter.export(html, src -> null));
        assertTrue(missing.get("word/document.xml").contains("文字还在"));
        assertFalse(missing.get("word/document.xml").contains("<w:drawing>"));
    }

    @Test
    public void testXmlEscapeAndSpecialChars() throws Exception {
        String html = "<div>a &lt; b &amp; c \"引号\" 中文🎉</div>";
        byte[] docx = DocxExporter.export(html);
        String doc = entryOf(docx, "word/document.xml");
        assertWellFormed(doc);
        assertTrue(doc.contains("a &lt; b &amp; c &quot;引号&quot; 中文🎉"));
    }
}
