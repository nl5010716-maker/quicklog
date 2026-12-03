package com.sea.quicklog;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 极简 HTML → .docx 转换器（纯 Java，无第三方依赖 except jsoup）。
 *
 * 为什么不用 Apache POI？POI 在 Android 上要背负 30MB+ 的依赖与 multidex 问题；
 * 而本应用的输入 HTML 由自家编辑器产生（div/p、br、b/i/u、font、span 内联样式），
 * 空间很小，自己写一层薄转换即可，产物是标准 OOXML，Word/WPS 直接打开。
 *
 * run 属性输出顺序遵循 OOXML CT_RPr 的 schema 顺序：b, i, strike, color, sz, szCs, u, shd。
 */
public final class DocxExporter {

    private static final String XML_HEAD =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>";
    private static final String W_NS =
            "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
            + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
            + " xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\""
            + " xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""
            + " xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"";

    private static final String BREAK_RUN = "<w:r><w:br/></w:r>";
    private static final String EMPTY_RUN =
            "<w:r><w:t xml:space=\"preserve\"></w:t></w:r>";

    private static final Map<String, String> NAMED_COLORS = new HashMap<>();
    static {
        NAMED_COLORS.put("black", "000000");
        NAMED_COLORS.put("white", "FFFFFF");
        NAMED_COLORS.put("red", "FF0000");
        NAMED_COLORS.put("green", "008000");
        NAMED_COLORS.put("blue", "0000FF");
        NAMED_COLORS.put("yellow", "FFFF00");
        NAMED_COLORS.put("orange", "FFA500");
        NAMED_COLORS.put("purple", "800080");
        NAMED_COLORS.put("gray", "808080");
        NAMED_COLORS.put("grey", "808080");
        NAMED_COLORS.put("silver", "C0C0C0");
        NAMED_COLORS.put("maroon", "800000");
        NAMED_COLORS.put("navy", "000080");
        NAMED_COLORS.put("teal", "008080");
        NAMED_COLORS.put("pink", "FFC0CB");
        NAMED_COLORS.put("brown", "A52A2A");
        NAMED_COLORS.put("cyan", "00FFFF");
        NAMED_COLORS.put("magenta", "FF00FF");
    }

    /** execCommand fontSize 1..7 对应的字号（半磅），同 Word 行为 */
    private static final int[] FONT_SIZE_MAP = {16, 20, 24, 28, 36, 48, 72};

    private DocxExporter() {}

    /** 导出时按 img 的 src（本应用存的是 file:// 路径）取图片字节；取不到返回 null */
    public interface ImageProvider {
        byte[] load(String src);
    }

    /** A4 正文可用宽度（EMU）：页宽 11906 twips 减左右边距各 1200 twips，1 twip = 635 EMU */
    private static final long CONTENT_WIDTH_EMU = 9506L * 635L;

    /** 96dpi 下 1px = 9525 EMU */
    private static final long EMU_PER_PX = 9525L;

    /** 入口：编辑器 HTML → docx 字节流；HTML 里已内嵌的 data URI 图片也会打进文档 */
    public static byte[] export(String html) {
        return export(html, null);
    }

    /** 入口：编辑器 HTML → docx 字节流；provider 读 file://，data URI 可直接解码 */
    public static byte[] export(String html, ImageProvider provider) {
        StringBuilder body = new StringBuilder();
        Element root = Jsoup.parseBodyFragment(html == null ? "" : html).body();
        ImageCollector images = new ImageCollector(provider);

        List<Node> children = new ArrayList<>(root.childNodes());
        if (children.isEmpty()) {
            body.append(paragraph(EMPTY_RUN));
        }
        for (Node node : children) {
            if (node instanceof TextNode) {
                String text = ((TextNode) node).text();
                if (!text.isEmpty()) {
                    body.append(paragraph(run(text, new Style())));
                }
            } else if (node instanceof Element) {
                Element el = (Element) node;
                String tag = el.tagName();
                if ("br".equals(tag)) {
                    body.append(paragraph(EMPTY_RUN));
                } else if (isBlock(tag)) {
                    body.append(blockParagraph(el, images));
                } else {
                    // 游离在 body 下的内联元素，整体并入一个段落
                    StringBuilder runs = new StringBuilder();
                    inline(el, new Style(), runs, images);
                    body.append(paragraph(runs.length() == 0 ? EMPTY_RUN : runs.toString()));
                }
            }
        }

        String documentXml = XML_HEAD + "<w:document " + W_NS + "><w:body>"
                + body + SECT_PR + "</w:body></w:document>";

        List<ZipPart> parts = new ArrayList<>();
        parts.add(ZipPart.text("[Content_Types].xml", CONTENT_TYPES));
        parts.add(ZipPart.text("_rels/.rels", ROOT_RELS));
        parts.add(ZipPart.text("word/document.xml", documentXml));
        parts.add(ZipPart.text("word/_rels/document.xml.rels", images.docRels()));
        parts.add(ZipPart.text("word/styles.xml", STYLES_XML));
        for (Media m : images.media()) {
            parts.add(new ZipPart("word/media/" + m.name, m.data));
        }
        return zip(parts);
    }

    // ---------- 解析 ----------

    private static boolean isBlock(String tag) {
        switch (tag) {
            case "div": case "p": case "h1": case "h2": case "h3": case "h4":
            case "h5": case "h6": case "li": case "blockquote": case "section":
            case "article": case "header": case "footer": case "figcaption":
            case "figure": case "caption":
                return true;
            default:
                return false;
        }
    }

    private static String blockParagraph(Element el, ImageCollector images) {
        StringBuilder runs = new StringBuilder();
        if ("li".equals(el.tagName())) {
            runs.append(run("• ", new Style()));
        }
        for (Node child : el.childNodes()) {
            inline(child, new Style(), runs, images);
        }
        return paragraph(runs.length() == 0 ? EMPTY_RUN : runs.toString());
    }

    /** 递归收集内联内容，遇到样式标签就叠加 Style */
    private static void inline(Node node, Style style, StringBuilder out, ImageCollector images) {
        if (node instanceof TextNode) {
            // \u200B（零宽空格）是编辑器里时间戳后的光标锚点，不该进 Word 文档
            String text = ((TextNode) node).text().replace("\u200B", "");
            if (!text.isEmpty()) {
                out.append(run(text, style));
            }
            return;
        }
        if (!(node instanceof Element)) {
            return;
        }
        Element el = (Element) node;
        if ("br".equals(el.tagName())) {
            out.append(BREAK_RUN);
            return;
        }
        // PATCH(QuickLog): 嵌套块级元素（v2.0 条目容器 ql-entry 里的回车换行 div）→ 换行
        if (isBlock(el.tagName())) {
            if (out.length() > 0) {
                out.append(BREAK_RUN);
            }
            for (Node child : el.childNodes()) {
                inline(child, style, out, images);
            }
            return;
        }
        // PATCH(QuickLog): 图片 → 内联 drawing
        if ("img".equals(el.tagName())) {
            String drawing = images.drawing(el);
            if (drawing != null) {
                out.append(drawing);
            }
            return;
        }
        Style s = style.copy();
        applyTag(el, s);
        applyCss(el.attr("style"), s);
        for (Node child : el.childNodes()) {
            inline(child, s, out, images);
        }
    }

    private static void applyTag(Element el, Style s) {
        String tag = el.tagName();
        switch (tag) {
            case "b": case "strong": s.bold = true; break;
            case "i": case "em": s.italic = true; break;
            case "u": s.underline = true; break;
            case "s": case "strike": case "del": s.strike = true; break;
            case "font":
                String color = parseColor(el.attr("color"));
                if (color != null) s.color = color;
                try {
                    int size = Integer.parseInt(el.attr("size").trim());
                    if (size >= 1 && size <= 7) s.sizeHalfPt = FONT_SIZE_MAP[size - 1];
                } catch (NumberFormatException ignored) {}
                break;
            default: break;
        }
    }

    private static void applyCss(String styleAttr, Style s) {
        if (styleAttr == null || styleAttr.isEmpty()) return;
        for (String decl : styleAttr.split(";")) {
            int idx = decl.indexOf(':');
            if (idx <= 0) continue;
            String prop = decl.substring(0, idx).trim().toLowerCase();
            String val = decl.substring(idx + 1).trim();
            switch (prop) {
                case "color": {
                    String c = parseColor(val);
                    if (c != null) s.color = c;
                    break;
                }
                case "background-color": case "background": {
                    String c = parseColor(val);
                    if (c == null) c = extractColor(val);
                    if (c != null) s.bg = c;
                    break;
                }
                case "font-weight": {
                    String v = val.toLowerCase();
                    if (v.equals("bold") || v.equals("bolder")) s.bold = true;
                    else {
                        try {
                            if (Integer.parseInt(v.replaceAll("[^0-9]", "")) >= 600) s.bold = true;
                        } catch (NumberFormatException ignored) {}
                    }
                    break;
                }
                case "font-style": {
                    String v = val.toLowerCase();
                    if (v.contains("italic") || v.contains("oblique")) s.italic = true;
                    break;
                }
                case "text-decoration":
                case "-webkit-text-decoration": {
                    String v = val.toLowerCase();
                    if (v.contains("underline")) s.underline = true;
                    if (v.contains("line-through")) s.strike = true;
                    break;
                }
                case "font-size": s.sizeHalfPt = parseFontSize(val); break;
                default: break;
            }
        }
    }

    // ---------- 颜色 / 字号 ----------

    /** 支持 #RGB、#RRGGBB、rgb(r,g,b)、rgba(r,g,b,a)、常用颜色名 */
    static String parseColor(String raw) {
        if (raw == null) return null;
        String v = raw.trim().toLowerCase();
        if (v.isEmpty()) return null;
        if (v.startsWith("#")) {
            String hex = v.substring(1);
            try {
                if (hex.length() == 6) {
                    Integer.parseInt(hex, 16);
                    return hex.toUpperCase();
                }
                if (hex.length() == 3) {
                    String exp = "" + hex.charAt(0) + hex.charAt(0)
                            + hex.charAt(1) + hex.charAt(1)
                            + hex.charAt(2) + hex.charAt(2);
                    return exp.toUpperCase();
                }
            } catch (NumberFormatException ignored) {}
            return null;
        }
        if (v.startsWith("rgb")) {
            String nums = v.replaceAll("[^0-9,\\.]", "");
            String[] parts = nums.split(",");
            if (parts.length >= 3) {
                try {
                    int r = clamp255(Float.parseFloat(parts[0].trim()));
                    int g = clamp255(Float.parseFloat(parts[1].trim()));
                    int b = clamp255(Float.parseFloat(parts[2].trim()));
                    return String.format("%02X%02X%02X", r, g, b);
                } catch (NumberFormatException ignored) {}
            }
            return null;
        }
        return NAMED_COLORS.get(v);
    }

    /** 从复合值（如 "rgb(1,2,3) none repeat scroll"）中抠出颜色 */
    private static String extractColor(String value) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(#[0-9a-fA-F]{3,6}|rgb\\([^)]*\\))")
                        .matcher(value);
        return m.find() ? parseColor(m.group()) : null;
    }

    private static int clamp255(float f) {
        return Math.max(0, Math.min(255, Math.round(f)));
    }

    /** pt → 半磅 ×2；px → ≈0.75pt ×2 = ×1.5；另支持 small/medium/large 等关键字 */
    static int parseFontSize(String raw) {
        String v = raw.trim().toLowerCase();
        try {
            if (v.endsWith("pt")) {
                return Math.round(Float.parseFloat(v.substring(0, v.length() - 2)) * 2);
            }
            if (v.endsWith("px")) {
                return Math.round(Float.parseFloat(v.substring(0, v.length() - 2)) * 1.5f);
            }
        } catch (NumberFormatException ignored) {}
        switch (v) {
            case "small": return 20;      // 10pt
            case "medium": return 24;     // 12pt
            case "large": return 28;      // 14pt
            case "x-large": return 36;    // 18pt
            case "xx-large": return 48;   // 24pt
            default: return 0;
        }
    }

    // ---------- 样式与 XML 生成 ----------

    private static final class Style {
        String color;
        String bg;
        boolean bold;
        boolean italic;
        boolean underline;
        boolean strike;
        int sizeHalfPt;

        Style copy() {
            Style s = new Style();
            s.color = color;
            s.bg = bg;
            s.bold = bold;
            s.italic = italic;
            s.underline = underline;
            s.strike = strike;
            s.sizeHalfPt = sizeHalfPt;
            return s;
        }
    }

    /** run 属性顺序遵循 CT_RPr schema：b, i, strike, color, sz, szCs, u, shd */
    private static String run(String text, Style style) {
        StringBuilder rPr = new StringBuilder();
        if (style.bold) rPr.append("<w:b/>");
        if (style.italic) rPr.append("<w:i/>");
        if (style.strike) rPr.append("<w:strike/>");
        if (style.color != null) {
            rPr.append("<w:color w:val=\"").append(style.color).append("\"/>");
        }
        if (style.sizeHalfPt > 0) {
            rPr.append("<w:sz w:val=\"").append(style.sizeHalfPt).append("\"/>")
               .append("<w:szCs w:val=\"").append(style.sizeHalfPt).append("\"/>");
        }
        if (style.underline) rPr.append("<w:u w:val=\"single\"/>");
        if (style.bg != null) {
            rPr.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"")
               .append(style.bg).append("\"/>");
        }
        String rPrXml = rPr.length() == 0 ? "" : "<w:rPr>" + rPr + "</w:rPr>";
        return "<w:r>" + rPrXml + "<w:t xml:space=\"preserve\">"
                + escape(text) + "</w:t></w:r>";
    }

    private static String paragraph(String runs) {
        return "<w:p>" + runs + "</w:p>";
    }

    private static String escape(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                default:
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
                        sb.append(c);
                    }
                    break;
            }
        }
        return sb.toString();
    }

    // ---------- 图片 ----------

    /** 一张要打进 docx 的图片 */
    private static final class Media {
        final String name;
        final byte[] data;

        Media(String name, byte[] data) {
            this.name = name;
            this.data = data;
        }
    }

    /** 收集正文里引用到的图片：去重、命名、生成 drawing XML 与关系表 */
    private static final class ImageCollector {
        private final ImageProvider provider;
        private final List<Media> media = new ArrayList<>();
        private final Map<String, Integer> indexBySrc = new HashMap<>();
        private int nextDocPrId = 1;

        ImageCollector(ImageProvider provider) {
            this.provider = provider;
        }

        List<Media> media() {
            return media;
        }

        /** 生成图片的 drawing；取不到图或尺寸时返回 null（正文里跳过这张图） */
        String drawing(Element img) {
            String src = img.attr("src");
            if (src.isEmpty()) return null;

            Integer idx = indexBySrc.get(src);
            if (idx == null) {
                byte[] data = provider == null ? null : provider.load(src);
                if (data == null || data.length == 0) {
                    data = LogImages.decodeDataUri(src);
                }
                if (data == null || data.length == 0) return null;
                int[] natural = readImageSize(data);
                if (natural == null) return null;
                idx = media.size();
                media.add(new Media(mediaName(idx, data), data));
                indexBySrc.put(src, idx);
            }

            int[] natural = readImageSize(media.get(idx).data);
            if (natural == null) return null;
            long cx = displayWidthEmu(img, natural[0]);
            long cy = Math.max(1L, cx * natural[1] / natural[0]);
            return inlineDrawing(idx + 2, nextDocPrId++, cx, cy);
        }

        /** word/_rels/document.xml.rels：rId1 留给 styles，图片从 rId2 开始 */
        String docRels() {
            StringBuilder sb = new StringBuilder(XML_HEAD);
            sb.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
            sb.append("<Relationship Id=\"rId1\"")
              .append(" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\"")
              .append(" Target=\"styles.xml\"/>");
            for (int i = 0; i < media.size(); i++) {
                sb.append("<Relationship Id=\"rId").append(i + 2)
                  .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\"")
                  .append(" Target=\"media/").append(media.get(i).name).append("\"/>");
            }
            sb.append("</Relationships>");
            return sb.toString();
        }
    }

    private static String mediaName(int index, byte[] data) {
        return "image" + (index + 1) + (isPng(data) ? ".png" : ".jpeg");
    }

    private static boolean isPng(byte[] data) {
        return data.length > 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
    }

    /** 优先按编辑器写入的 style="width:xx%" 换算，否则按原始像素（不超过正文宽） */
    private static long displayWidthEmu(Element img, int naturalWidth) {
        int percent = parseWidthPercent(img);
        if (percent > 0) {
            return CONTENT_WIDTH_EMU * percent / 100;
        }
        return Math.min((long) naturalWidth * EMU_PER_PX, CONTENT_WIDTH_EMU);
    }

    private static int parseWidthPercent(Element img) {
        String style = img.attr("style");
        if (style == null || style.isEmpty()) return 0;
        for (String decl : style.split(";")) {
            int idx = decl.indexOf(':');
            if (idx <= 0) continue;
            String prop = decl.substring(0, idx).trim().toLowerCase();
            if (!"width".equals(prop)) continue;
            String val = decl.substring(idx + 1).trim();
            if (!val.endsWith("%")) continue;
            try {
                return Math.round(Float.parseFloat(val.substring(0, val.length() - 1)));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /** OOXML 内联图片（wp:inline + pic:pic），命名空间在 w:document 根上统一声明 */
    private static String inlineDrawing(int relId, int docPrId, long cx, long cy) {
        return "<w:r><w:drawing>"
                + "<wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">"
                + "<wp:extent cx=\"" + cx + "\" cy=\"" + cy + "\"/>"
                + "<wp:effectExtent l=\"0\" t=\"0\" r=\"0\" b=\"0\"/>"
                + "<wp:docPr id=\"" + docPrId + "\" name=\"Picture " + docPrId + "\"/>"
                + "<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>"
                + "<a:graphic>"
                + "<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">"
                + "<pic:pic>"
                + "<pic:nvPicPr><pic:cNvPr id=\"" + docPrId + "\" name=\"Picture " + docPrId + "\"/>"
                + "<pic:cNvPicPr/></pic:nvPicPr>"
                + "<pic:blipFill><a:blip r:embed=\"rId" + relId + "\"/>"
                + "<a:stretch><a:fillRect/></a:stretch></pic:blipFill>"
                + "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/>"
                + "<a:ext cx=\"" + cx + "\" cy=\"" + cy + "\"/></a:xfrm>"
                + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>"
                + "</pic:pic></a:graphicData></a:graphic>"
                + "</wp:inline></w:drawing></w:r>";
    }

    /** 只读图片头部拿像素宽高：PNG 的 IHDR / JPEG 的 SOFn；识别不了返回 null */
    static int[] readImageSize(byte[] data) {
        if (isPng(data) && data.length >= 24) {
            int w = readIntBE(data, 16);
            int h = readIntBE(data, 20);
            if (w > 0 && h > 0) return new int[] {w, h};
        }
        if (data.length > 4 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) {
            int i = 2;
            while (i + 9 < data.length) {
                if ((data[i] & 0xFF) != 0xFF) {
                    i++;
                    continue;
                }
                int marker = data[i + 1] & 0xFF;
                if (marker == 0xFF) {
                    i++;
                    continue;
                }
                // SOF0..SOF15，排除 DHT(C4) / JPG(C8) / DAC(CC)
                if (marker >= 0xC0 && marker <= 0xCF
                        && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    int h = ((data[i + 5] & 0xFF) << 8) | (data[i + 6] & 0xFF);
                    int w = ((data[i + 7] & 0xFF) << 8) | (data[i + 8] & 0xFF);
                    return (w > 0 && h > 0) ? new int[] {w, h} : null;
                }
                if (marker == 0xD8 || marker == 0xD9 || (marker >= 0xD0 && marker <= 0xD7)) {
                    i += 2;
                    continue;
                }
                int len = ((data[i + 2] & 0xFF) << 8) | (data[i + 3] & 0xFF);
                if (len < 2) return null;
                i += 2 + len;
            }
        }
        return null;
    }

    private static int readIntBE(byte[] d, int off) {
        return ((d[off] & 0xFF) << 24) | ((d[off + 1] & 0xFF) << 16)
                | ((d[off + 2] & 0xFF) << 8) | (d[off + 3] & 0xFF);
    }

    // ---------- 打包 ----------

    private static final class ZipPart {
        final String name;
        final byte[] data;

        ZipPart(String name, byte[] data) {
            this.name = name;
            this.data = data;
        }

        static ZipPart text(String name, String text) {
            return new ZipPart(name, text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] zip(List<ZipPart> parts) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zos = new ZipOutputStream(bos);
            for (ZipPart p : parts) {
                zos.putNextEntry(new ZipEntry(p.name));
                zos.write(p.data);
                zos.closeEntry();
            }
            zos.close();
            return bos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("docx 打包失败", e);
        }
    }

    // ---------- OOXML 模板 ----------

    private static final String SECT_PR =
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>"
            + "<w:pgMar w:top=\"1440\" w:right=\"1200\" w:bottom=\"1440\" w:left=\"1200\""
            + " w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/>"
            + "<w:cols w:space=\"720\"/><w:docGrid w:linePitch=\"360\"/></w:sectPr>";

    private static final String CONTENT_TYPES = XML_HEAD
            + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
            + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
            + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>"
            + "<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>"
            + "<Default Extension=\"png\" ContentType=\"image/png\"/>"
            + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
            + "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>"
            + "</Types>";

    private static final String ROOT_RELS = XML_HEAD
            + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
            + "</Relationships>";

    /** 默认样式：中文宋体 / 西文 Calibri / 11pt，段后 6pt */
    private static final String STYLES_XML = XML_HEAD
            + "<w:styles " + W_NS + ">"
            + "<w:docDefaults><w:rPrDefault><w:rPr>"
            + "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"宋体\" w:cs=\"Times New Roman\"/>"
            + "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/>"
            + "<w:lang w:val=\"en-US\" w:eastAsia=\"zh-CN\" w:bidi=\"ar-SA\"/>"
            + "</w:rPr></w:rPrDefault>"
            + "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:pPrDefault>"
            + "</w:docDefaults>"
            + "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\">"
            + "<w:name w:val=\"Normal\"/><w:qFormat/>"
            + "</w:style></w:styles>";
}
