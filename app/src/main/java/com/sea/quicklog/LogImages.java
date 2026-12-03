package com.sea.quicklog;

import java.io.File;
import java.net.URI;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 日志图片的可移植化工具。
 *
 * 旧版把图片以 file:///... 的绝对路径写进 log.html，路径在换存储位置、换手机或拷到电脑后
 * 就失效。这里只在导出时把能读到的图片临时转成 data URI（直接嵌进 HTML 的图片字节），
 * 同时把原路径保留在 data-file-src。主日志和编辑器继续使用轻量 file://，不把 base64
 * 放进每次自动保存和打字的主路径。
 */
public final class LogImages {

    private static final Pattern IMG_TAG = Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_IMG_SRC = Pattern.compile(
            "(?i)<img\\b[^>]*\\ssrc\\s*=\\s*([\"'])(?!data:)[^\"']+\\1");
    private static final Pattern DATA_URI = Pattern.compile(
            "(?is)^data:image/[a-z0-9.+-]+;base64,(.*)$");

    private LogImages() {}

    /** 按原始 src 取图片字节；返回 null 表示这张图暂时读不到。 */
    public interface Loader {
        byte[] load(String src);
    }

    /** 编辑器加载时判断旧图片文件是否还能找到；找不到就继续用内嵌图片显示。 */
    public interface FileChecker {
        boolean exists(String src);
    }

    /**
     * 把 HTML 中能读取的 file:// 图片内嵌为 data URI。
     * 只改 img 标签，其它正文字节原样保留；没有图片需要变化时直接返回原字符串。
     */
    public static String embedImages(String html, Loader loader) {
        if (html == null || html.isEmpty() || loader == null) return html;
        // 新日志的图片已经是 data URI：快速返回，不在每次保存时复制整篇 base64 正文
        if (!FILE_IMG_SRC.matcher(html).find()) return html;
        Matcher tags = IMG_TAG.matcher(html);
        // Android 26 只有 StringBuffer 版 appendReplacement/appendTail；StringBuilder 版是 API 34
        StringBuffer out = new StringBuffer(html.length() + 256);
        boolean changed = false;
        while (tags.find()) {
            String oldTag = tags.group();
            String newTag = embedTag(oldTag, loader);
            if (!oldTag.equals(newTag)) changed = true;
            tags.appendReplacement(out, Matcher.quoteReplacement(newTag));
        }
        tags.appendTail(out);
        return changed ? out.toString() : html;
    }

    /**
     * 给编辑器用的轻量 HTML：data URI 图片恢复成 file:// 引用，避免 base64 常驻 WebView DOM。
     * 只有旧文件仍存在时才替换；文件缺失就保留内嵌图片，照常显示。
     */
    public static String forEditor(String html, FileChecker checker) {
        if (html == null || html.isEmpty() || checker == null) return html;
        if (html.indexOf("data:image/") < 0) return html;
        Matcher tags = IMG_TAG.matcher(html);
        StringBuffer out = new StringBuffer(html.length() + 256);
        boolean changed = false;
        while (tags.find()) {
            String oldTag = tags.group();
            String src = unescapeAttr(getAttr(oldTag, "src"));
            String newTag = oldTag;
            if (isDataUri(src)) {
                String fileSrc = unescapeAttr(getAttr(oldTag, "data-file-src"));
                if (!fileSrc.isEmpty() && checker.exists(fileSrc)) {
                    newTag = setAttr(oldTag, "src", fileSrc);
                }
            }
            if (!oldTag.equals(newTag)) changed = true;
            tags.appendReplacement(out, Matcher.quoteReplacement(newTag));
        }
        tags.appendTail(out);
        return changed ? out.toString() : html;
    }

    private static String embedTag(String tag, Loader loader) {
        String src = unescapeAttr(getAttr(tag, "src"));
        if (src.isEmpty() || isDataUri(src)) return tag;
        byte[] data;
        try {
            data = loader.load(src);
        } catch (Exception ignored) {
            return tag;
        }
        if (data == null || data.length == 0) return tag;
        String mime = mimeType(data);
        if (mime == null) return tag;
        String updated = setAttr(tag, "src", toDataUri(data));
        return setAttr(updated, "data-file-src", src);
    }

    /** 图片字节 → data URI；识别不了格式时返回 null。 */
    public static String toDataUri(byte[] data) {
        String mime = mimeType(data);
        if (mime == null) return null;
        return "data:" + mime + ";base64,"
                + Base64.getEncoder().encodeToString(data);
    }

    /** 解析 data:image/...;base64,...；不是 data URI 或内容损坏时返回 null。 */
    public static byte[] decodeDataUri(String src) {
        if (src == null) return null;
        Matcher matcher = DATA_URI.matcher(src.trim());
        if (!matcher.matches()) return null;
        try {
            String encoded = matcher.group(1).replaceAll("\\s", "");
            return Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static boolean isDataUri(String src) {
        return src != null && DATA_URI.matcher(src.trim()).matches();
    }

    /**
     * 解析旧日志里的图片路径。依次尝试：原路径、log.html 同目录、旧/新 images 目录同名文件。
     * 这样即使存储位置搬过家，只要图片文件还在某个 QuickLog 图片目录里，旧日志仍能恢复显示。
     */
    public static File resolveFile(String src, File logFile, List<File> imageDirs) {
        if (src == null || src.trim().isEmpty() || isDataUri(src.trim())) return null;
        String raw = src.trim();
        if (raw.startsWith("content:")) return null;

        String path = raw;
        if (raw.startsWith("file:")) {
            try {
                URI uri = new URI(raw);
                path = uri.getPath();
            } catch (Exception ignored) {
                path = raw.substring("file:".length());
            }
        } else {
            try {
                URI uri = new URI(raw);
                if (uri.getPath() != null) path = uri.getPath();
            } catch (Exception ignored) {
                // 普通路径里可能有空格，按原字符串继续尝试
            }
        }
        if (path == null || path.isEmpty()) return null;

        File direct = new File(path);
        if (direct.isFile()) return direct;

        File parent = logFile == null ? null : logFile.getParentFile();
        if (parent != null && !direct.isAbsolute()) {
            File relative = new File(parent, path);
            if (relative.isFile()) return relative;
        }

        String name = direct.getName();
        if (name.isEmpty()) return null;
        if (parent != null) {
            File besideImages = new File(new File(parent, "images"), name);
            if (besideImages.isFile()) return besideImages;
        }
        if (imageDirs != null) {
            for (File dir : imageDirs) {
                if (dir == null) continue;
                File candidate = new File(dir, name);
                if (candidate.isFile()) return candidate;
            }
        }
        return null;
    }

    /** 按文件头识别 MIME；导入图片统一是 JPEG，兼容旧 PNG/GIF/WebP。 */
    public static String mimeType(byte[] data) {
        if (data == null || data.length < 12) return null;
        if ((data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return "image/png";
        }
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F') {
            return "image/gif";
        }
        if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private static String getAttr(String tag, String name) {
        Matcher matcher = attrMatcher(tag, name);
        if (!matcher.find()) return "";
        if (matcher.group(1) != null) return matcher.group(1);
        if (matcher.group(2) != null) return matcher.group(2);
        return matcher.group(3);
    }

    private static String setAttr(String tag, String name, String value) {
        Matcher matcher = attrMatcher(tag, name);
        String escaped = escapeAttr(value);
        if (matcher.find()) {
            StringBuilder out = new StringBuilder(tag);
            // matcher 包含属性前的一个空白，替换时补回来，避免生成 <imgsrc=...>
            out.replace(matcher.start(), matcher.end(), " " + name + "=\"" + escaped + "\"");
            return out.toString();
        }
        int close = tag.endsWith("/>") ? tag.length() - 2 : tag.length() - 1;
        return tag.substring(0, close) + " " + name + "=\"" + escaped + "\"" + tag.substring(close);
    }

    private static Matcher attrMatcher(String tag, String name) {
        return Pattern.compile(
                "(?i)(?:\\s)" + Pattern.quote(name)
                        + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))"
        ).matcher(tag);
    }

    private static String escapeAttr(String value) {
        return value.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    private static String unescapeAttr(String value) {
        return value.replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }
}
