package jp.wasabeef.richeditor;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Copyright (C) 2020 Wasabeef
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

public class RichEditor extends WebView {

  public enum Type {
    BOLD,
    ITALIC,
    SUBSCRIPT,
    SUPERSCRIPT,
    STRIKETHROUGH,
    UNDERLINE,
    H1,
    H2,
    H3,
    H4,
    H5,
    H6,
    ORDEREDLIST,
    UNORDEREDLIST,
    JUSTIFYCENTER,
    JUSTIFYFULL,
    JUSTIFYLEFT,
    JUSTIFYRIGHT
  }

  public interface OnTextChangeListener {

    void onTextChange(String text);
  }

  public interface OnDecorationStateListener {

    void onStateChangeListener(String text, List<Type> types);
  }

  public interface AfterInitialLoadListener {

    void onAfterInitialLoad(boolean isReady);
  }

  // PATCH(QuickLog): 编辑器内图片被长按时回调，交给宿主弹菜单（换图/改宽度/排版/删除）
  public interface OnImageActionListener {

    void onImageAction(String action, String src, String percent, String floatMode);
  }

  // PATCH(QuickLog v2.4): 选中文字后点了「🤖 问 AI」→ 通知宿主去开内嵌的 DeepSeek
  public interface OnAskAiListener {

    void onAskAi();
  }

  private static final String SETUP_HTML = "file:///android_asset/editor.html";
  private static final String CALLBACK_SCHEME = "re-callback://";
  private static final String STATE_SCHEME = "re-state://";
  // PATCH(QuickLog): 图片长按事件回传通道
  private static final String IMAGE_SCHEME = "re-image://";
  // PATCH(QuickLog v2.4): 「问 AI」按钮回传通道
  private static final String AI_SCHEME = "re-ai://";
  private boolean isReady = false;
  private String mContents;
  private OnTextChangeListener mTextChangeListener;
  private OnDecorationStateListener mDecorationStateListener;
  private AfterInitialLoadListener mLoadListener;
  private OnImageActionListener mImageActionListener;
  private OnAskAiListener mAskAiListener;

  public RichEditor(Context context) {
    this(context, null);
  }

  public RichEditor(Context context, AttributeSet attrs) {
    this(context, attrs, android.R.attr.webViewStyle);
  }

  @SuppressLint("SetJavaScriptEnabled")
  public RichEditor(Context context, AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);

    setVerticalScrollBarEnabled(false);
    setHorizontalScrollBarEnabled(false);
    getSettings().setJavaScriptEnabled(true);
    // PATCH(QuickLog): 图片存在 app 私有目录、用 file:// 引用，需放开本地文件访问
    getSettings().setAllowFileAccess(true);
    getSettings().setAllowFileAccessFromFileURLs(true);
    setWebChromeClient(new WebChromeClient());
    setWebViewClient(createWebviewClient());
    // PATCH(QuickLog): 图片长按交给 JS 弹自定义菜单，屏蔽系统「保存图片」菜单
    setOnLongClickListener(new View.OnLongClickListener() {
      @Override
      public boolean onLongClick(View v) {
        WebView.HitTestResult result = getHitTestResult();
        if (result != null) {
          int type = result.getType();
          if (type == WebView.HitTestResult.IMAGE_TYPE
            || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return true;
          }
        }
        return false;
      }
    });
    loadUrl(SETUP_HTML);

    applyAttributes(context, attrs);
  }

  protected EditorWebViewClient createWebviewClient() {
    return new EditorWebViewClient();
  }

  public void setOnTextChangeListener(OnTextChangeListener listener) {
    mTextChangeListener = listener;
  }

  public void setOnDecorationChangeListener(OnDecorationStateListener listener) {
    mDecorationStateListener = listener;
  }

  public void setOnInitialLoadListener(AfterInitialLoadListener listener) {
    mLoadListener = listener;
    // PATCH(QuickLog v2.2): 构造函数里就 loadUrl 了，页面有可能在监听器挂上之前已经加载完成。
    // 那种情况下回调会被吞掉，宿主永远以为「还没就绪」，深色模式 / 分割线设置再也不会下发
    // —— 表现就是「界面变黑了、文档背景还是白的」。这里补一次即时回调，堵住这个时序漏洞。
    if (listener != null && isReady) {
      listener.onAfterInitialLoad(true);
    }
  }

  // PATCH(QuickLog): 图片长按事件（action = open），宿主据此弹菜单
  public void setOnImageActionListener(OnImageActionListener listener) {
    mImageActionListener = listener;
  }

  // PATCH(QuickLog v2.4): 「🤖 问 AI」点击回调
  public void setOnAskAiListener(OnAskAiListener listener) {
    mAskAiListener = listener;
  }

  private void callback(String text) {
    mContents = text.replaceFirst(CALLBACK_SCHEME, "");
    if (mTextChangeListener != null) {
      mTextChangeListener.onTextChange(mContents);
    }
  }

  // PATCH(QuickLog v2.4): 「🤖 问 AI」被点 → 宿主自己用 RE.selectedText() 取选中的文字
  private void askAi() {
    if (mAskAiListener != null) {
      mAskAiListener.onAskAi();
    }
  }

  private void stateCheck(String text) {
    String state = text.replaceFirst(STATE_SCHEME, "").toUpperCase(Locale.ENGLISH);
    List<Type> types = new ArrayList<>();
    for (Type type : Type.values()) {
      if (TextUtils.indexOf(state, type.name()) != -1) {
        types.add(type);
      }
    }

    if (mDecorationStateListener != null) {
      mDecorationStateListener.onStateChangeListener(state, types);
    }
  }

  // PATCH(QuickLog): 解析 re-image:// 回传的 JSON（图片长按 → 宿主弹菜单）
  private void imageAction(String text) {
    String json = text.replaceFirst(IMAGE_SCHEME, "");
    try {
      JSONObject obj = new JSONObject(json);
      if (mImageActionListener != null) {
        mImageActionListener.onImageAction(
          obj.optString("action"), obj.optString("src"), obj.optString("percent"),
          obj.optString("float"));
      }
    } catch (JSONException ignored) {
      // 无法解析的回传直接忽略
    }
  }

  private void applyAttributes(Context context, AttributeSet attrs) {    final int[] attrsArray = new int[]{
      android.R.attr.gravity
    };
    TypedArray ta = context.obtainStyledAttributes(attrs, attrsArray);

    int gravity = ta.getInt(0, NO_ID);
    switch (gravity) {
      case Gravity.LEFT:
        exec("javascript:RE.setTextAlign(\"left\")");
        break;
      case Gravity.RIGHT:
        exec("javascript:RE.setTextAlign(\"right\")");
        break;
      case Gravity.TOP:
        exec("javascript:RE.setVerticalAlign(\"top\")");
        break;
      case Gravity.BOTTOM:
        exec("javascript:RE.setVerticalAlign(\"bottom\")");
        break;
      case Gravity.CENTER_VERTICAL:
        exec("javascript:RE.setVerticalAlign(\"middle\")");
        break;
      case Gravity.CENTER_HORIZONTAL:
        exec("javascript:RE.setTextAlign(\"center\")");
        break;
      case Gravity.CENTER:
        exec("javascript:RE.setVerticalAlign(\"middle\")");
        exec("javascript:RE.setTextAlign(\"center\")");
        break;
    }

    ta.recycle();
  }

  public void setHtml(String contents) {
    if (contents == null) {
      contents = "";
    }
    try {
      exec("javascript:RE.setHtml('" + URLEncoder.encode(contents, "UTF-8") + "');");
    } catch (UnsupportedEncodingException e) {
      // No handling
    }
    mContents = contents;
  }

  /**
   * PATCH(QuickLog v2.2): 可靠地把整篇正文灌进编辑器。
   *
   * 为什么不用 setHtml()：它把整篇正文 URL 编码后拼成一个 JS 字面量再 evaluateJavascript，
   * 中文经 UTF-8 百分号编码会膨胀约 3 倍（几十万字符的日志很容易拼出超长脚本），
   * 超长脚本一旦被截断/丢弃，编辑器就只剩空文档 —— 用户看到「打开只有一条」「整篇空白」，
   * 接着随便输入一点东西，就把这个空壳写回磁盘，正文档就真没了。
   *
   * 这里改成「按 UTF-16 安全切块 + JSON 字符串转义（不膨胀）逐块下发」，
   * 全部传完后由 JS 侧一次性写入并顺手做结构升级，最后回调宿主告知完成。
   *
   * @param contents 要灌入的正文 HTML
   * @param done     全部传完后的回调（拿到的是写入后的子节点数，仅作完成信号用），可为 null
   */
  public void setHtmlChunked(String contents, final ValueCallback<String> done) {
    final String src = contents == null ? "" : contents;
    final int CHUNK = 16000;            // 每块字符数：远低于任何脚本长度限制，多传几次而已
    final int n = src.length();
    final List<String> parts = new ArrayList<>();
    int idx = 0;
    while (idx < n) {
      int end = Math.min(n, idx + CHUNK);
      // 不要把代理对（emoji 等）从中间切开，否则会写出半个字符
      if (end < n && Character.isHighSurrogate(src.charAt(end - 1))) {
        end++;
      }
      parts.add(src.substring(idx, end));
      idx = end;
    }
    if (parts.isEmpty()) {
      parts.add("");
    }
    exec("javascript:RE.beginHtml(" + parts.size() + ");");
    for (int i = 0; i < parts.size(); i++) {
      exec("javascript:RE.pushHtml(" + i + "," + jsQuote(parts.get(i)) + ");");
    }
    exec("javascript:RE.endHtml();");
    if (done != null) {
      // 脚本按提交顺序在渲染线程里执行，所以这一句一定跑在 endHtml 之后
      execWithCallback("RE.editor ? String(RE.editor.childNodes.length) : '-1'", done);
    }
  }

  /** 把字符串转成安全的 JS 字符串字面量（JSON 转义 + U+2028/2029，后者在旧解析器里是换行） */
  private static String jsQuote(String s) {
    StringBuilder sb = new StringBuilder(s.length() + 16);
    sb.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"':  sb.append("\\\"");  break;
        case '\\': sb.append("\\\\");  break;
        case '\n': sb.append("\\n");   break;
        case '\r': sb.append("\\r");   break;
        case '\t': sb.append("\\t");   break;
        case '\u2028': sb.append("\\u2028"); break;
        case '\u2029': sb.append("\\u2029"); break;
        default:
          if (c < 0x20) {
            sb.append(String.format(Locale.US, "\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
      }
    }
    sb.append('"');
    return sb.toString();
  }

  public String getHtml() {
    return mContents;
  }

  /**
   * PATCH(QuickLog v2.1): 从 DOM 直接读取编辑器 HTML。
   *
   * 为什么需要它：getHtml() 返回的 mContents 是 JS 经 re-callback:// 异步回传的字符串，
   * 走 window.location.href 导航，连续多次 RE.callback() 可能只送达最后一个 → mContents 会滞后。
   * 一旦拿滞后值去写盘 / 清孤儿图片，正文里图片还在、文件却被删，图片就"变成一个符号"。
   * 这里用 evaluateJavascript 同步读 RE.editor.innerHTML（DOM 直读），返回 JSON 字符串，
   * 由调用方解引号后使用，结果确定、不丢包。
   */
  public void getHtmlAsync(ValueCallback<String> callback) {
    if (callback == null) return;
    if (!isReady) {
      // 页面还没就绪：回一个「空的 JSON 字符串」而不是 mContents。
      // mContents 现在只是变化信号（不再是正文），万一被当成正文写盘就是数据事故；
      // 空字符串会被宿主的「空内容不覆盖磁盘」保护挡下，安全。
      callback.onReceiveValue("\"\"");
      return;
    }
    evaluateJavascript("(function(){try{return RE.editor.innerHTML;}catch(e){return '';}})()", callback);
  }

  public void setEditorFontColor(int color) {
    String hex = convertHexColorString(color);
    exec("javascript:RE.setBaseTextColor('" + hex + "');");
  }

  public void setEditorFontSize(int px) {
    exec("javascript:RE.setBaseFontSize('" + px + "px');");
  }

  @Override
  public void setPadding(int left, int top, int right, int bottom) {
    super.setPadding(left, top, right, bottom);
    exec("javascript:RE.setPadding('" + left + "px', '" + top + "px', '" + right + "px', '" + bottom
      + "px');");
  }

  @Override
  public void setPaddingRelative(int start, int top, int end, int bottom) {
    // still not support RTL.
    setPadding(start, top, end, bottom);
  }

  public void setEditorBackgroundColor(int color) {
    setBackgroundColor(color);
  }

  @Override
  public void setBackgroundColor(int color) {
    super.setBackgroundColor(color);
  }

  @Override
  public void setBackgroundResource(int resid) {
    Bitmap bitmap = Utils.decodeResource(getContext(), resid);
    String base64 = Utils.toBase64(bitmap);
    bitmap.recycle();

    exec("javascript:RE.setBackgroundImage('url(data:image/png;base64," + base64 + ")');");
  }

  @Override
  public void setBackground(Drawable background) {
    Bitmap bitmap = Utils.toBitmap(background);
    String base64 = Utils.toBase64(bitmap);
    bitmap.recycle();

    exec("javascript:RE.setBackgroundImage('url(data:image/png;base64," + base64 + ")');");
  }

  public void setBackground(String url) {
    exec("javascript:RE.setBackgroundImage('url(" + url + ")');");
  }

  public void setEditorWidth(int px) {
    exec("javascript:RE.setWidth('" + px + "px');");
  }

  public void setEditorHeight(int px) {
    exec("javascript:RE.setHeight('" + px + "px');");
  }

  public void setPlaceholder(String placeholder) {
    exec("javascript:RE.setPlaceholder('" + placeholder + "');");
  }

  public void setInputEnabled(Boolean inputEnabled) {
    exec("javascript:RE.setInputEnabled(" + inputEnabled + ")");
  }

  public void loadCSS(String cssFile) {
    String jsCSSImport = "(function() {" +
      "    var head  = document.getElementsByTagName(\"head\")[0];" +
      "    var link  = document.createElement(\"link\");" +
      "    link.rel  = \"stylesheet\";" +
      "    link.type = \"text/css\";" +
      "    link.href = \"" + cssFile + "\";" +
      "    link.media = \"all\";" +
      "    head.appendChild(link);" +
      "}) ();";
    exec("javascript:" + jsCSSImport + "");
  }

  public void undo() {
    exec("javascript:RE.undo();");
  }

  public void redo() {
    exec("javascript:RE.redo();");
  }

  public void setBold() {
    exec("javascript:RE.setBold();");
  }

  public void setItalic() {
    exec("javascript:RE.setItalic();");
  }

  public void setSubscript() {
    exec("javascript:RE.setSubscript();");
  }

  public void setSuperscript() {
    exec("javascript:RE.setSuperscript();");
  }

  public void setStrikeThrough() {
    exec("javascript:RE.setStrikeThrough();");
  }

  public void setUnderline() {
    exec("javascript:RE.setUnderline();");
  }

  public void setTextColor(int color) {
    exec("javascript:RE.prepareInsert();");

    String hex = convertHexColorString(color);
    exec("javascript:RE.setTextColor('" + hex + "');");
  }

  public void setTextBackgroundColor(int color) {
    exec("javascript:RE.prepareInsert();");

    String hex = convertHexColorString(color);
    exec("javascript:RE.setTextBackgroundColor('" + hex + "');");
  }

  /**
   * 字号档位 1-7。QuickLog 只用 2 / 4 / 6 三档（小 / 中 / 大），
   * 真实像素由 style.css 的 #editor font[size] 规则定（14 / 18 / 30px）。
   * 先 prepareInsert 备份选区：点原生按钮会让 WebView 失焦，
   * JS 侧的 RE.setFontSize 再 restorerange 回来，execCommand 才有落点。
   */
  public void setFontSize(int fontSize) {
    if (fontSize > 7 || fontSize < 1) {
      Log.e("RichEditor", "Font size should have a value between 1-7");
    }
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.setFontSize('" + fontSize + "');");
  }

  /**
   * QuickLog：字号档位 + 可选粗体。
   * 实际像素由 style.css 的 #editor font[size] 规则决定，
   * 这里只为保持调用签名稳定，bold 参数不再参与（避免动到 color）。
   */
  public void setFontSize(int fontSize, boolean bold) {
    setFontSize(fontSize);
  }

  public void removeFormat() {
    exec("javascript:RE.removeFormat();");
  }

  public void setHeading(int heading) {
    exec("javascript:RE.setHeading('" + heading + "');");
  }

  public void setIndent() {
    exec("javascript:RE.setIndent();");
  }

  public void setOutdent() {
    exec("javascript:RE.setOutdent();");
  }

  public void setAlignLeft() {
    exec("javascript:RE.setJustifyLeft();");
  }

  public void setAlignCenter() {
    exec("javascript:RE.setJustifyCenter();");
  }

  public void setAlignRight() {
    exec("javascript:RE.setJustifyRight();");
  }

  public void setBlockquote() {
    exec("javascript:RE.setBlockquote();");
  }

  public void setBullets() {
    exec("javascript:RE.setBullets();");
  }

  public void setNumbers() {
    exec("javascript:RE.setNumbers();");
  }

  public void insertImage(String url, String alt) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertImage('" + url + "', '" + alt + "');");
  }

  /**
   * the image according to the specific width of the image automatically
   *
   * @param url
   * @param alt
   * @param width
   */
  public void insertImage(String url, String alt, int width) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertImageW('" + url + "', '" + alt + "','" + width + "');");
  }

  /**
   * {@link RichEditor#insertImage(String, String)} will show the original size of the image.
   * So this method can manually process the image by adjusting specific width and height to fit into different mobile screens.
   *
   * @param url
   * @param alt
   * @param width
   * @param height
   */
  public void insertImage(String url, String alt, int width, int height) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertImageWH('" + url + "', '" + alt + "','" + width + "', '" + height + "');");
  }

  public void insertVideo(String url) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertVideo('" + url + "');");
  }

  public void insertVideo(String url, int width) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertVideoW('" + url + "', '" + width + "');");
  }

  public void insertVideo(String url, int width, int height) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertVideoWH('" + url + "', '" + width + "', '" + height + "');");
  }

  public void insertAudio(String url) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertAudio('" + url + "');");
  }

  public void insertYoutubeVideo(String url) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertYoutubeVideo('" + url + "');");
  }

  public void insertYoutubeVideo(String url, int width) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertYoutubeVideoW('" + url + "', '" + width + "');");
  }

  public void insertYoutubeVideo(String url, int width, int height) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertYoutubeVideoWH('" + url + "', '" + width + "', '" + height + "');");
  }

  public void insertLink(String href, String title) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertLink('" + href + "', '" + title + "');");
  }

  public void insertTodo() {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.setTodo('" + Utils.getCurrentTime() + "');");
  }

  // PATCH(QuickLog): expose insertHTML so the app can insert timestamp blocks.
  // NOTE: keep `html` free of single quotes; it is inlined into a JS string.
  public void insertHTML(String html) {
    exec("javascript:RE.prepareInsert();");
    exec("javascript:RE.insertHTML('" + html + "');");
  }

  // PATCH(QuickLog): 图片再编辑 —— 换图 / 改显示宽度 / 删除，作用于长按选中的那张图
  public void updateImage(String url, String alt) {
    exec("javascript:RE.updateImage('" + url + "', '" + alt + "');");
  }

  /** 换图时同时记录原文件路径，保证旧版本和备份还能复用 images/ 文件 */
  public void updateImage(String url, String alt, String fileSrc) {
    exec("javascript:RE.updateImage('" + url + "', '" + alt + "', '" + fileSrc + "');");
  }

  public void setImageWidth(String percent) {
    exec("javascript:RE.setImageWidth('" + percent + "');");
  }

  // PATCH(QuickLog): 杂志式排版 —— 设置长按选中图片的环绕方式（"" / "left" / "right"）
  public void setImageFloat(String mode) {
    exec("javascript:RE.setImageFloat('" + mode + "');");
  }

  public void setImageNaturalSize(int width, int height) {
    exec("javascript:RE.setImageNaturalSize('" + width + "', '" + height + "');");
  }

  public void removeCurrentImage() {
    exec("javascript:RE.removeCurrentImage();");
  }

  public void clearImageSelection() {
    exec("javascript:RE.clearImageSelection();");
  }

  public void focusEditor() {
    requestFocus();
    exec("javascript:RE.focus();");
  }

  public void clearFocusEditor() {
    exec("javascript:RE.blurFocus();");
  }

  private String convertHexColorString(int color) {
    return String.format("#%06X", (0xFFFFFF & color));
  }

  protected void exec(final String trigger) {
    if (isReady) {
      load(trigger);
    } else {
      postDelayed(new Runnable() {
        @Override
        public void run() {
          exec(trigger);
        }
      }, 100);
    }
  }

  /** PATCH(QuickLog v2.2): 需要拿返回值的脚本，同样等页面就绪后再执行 */
  protected void execWithCallback(final String script, final ValueCallback<String> callback) {
    if (isReady) {
      evaluateJavascript(script, callback);
    } else {
      postDelayed(new Runnable() {
        @Override
        public void run() {
          execWithCallback(script, callback);
        }
      }, 100);
    }
  }

  private void load(String trigger) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
      evaluateJavascript(trigger, null);
    } else {
      loadUrl(trigger);
    }
  }

  protected class EditorWebViewClient extends WebViewClient {
    @Override
    public void onPageFinished(WebView view, String url) {
      isReady = url.equalsIgnoreCase(SETUP_HTML);
      if (mLoadListener != null) {
        mLoadListener.onAfterInitialLoad(isReady);
      }
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
      String decode = Uri.decode(url);

      if (TextUtils.indexOf(url, CALLBACK_SCHEME) == 0) {
        callback(decode);
        return true;
      } else if (TextUtils.indexOf(url, STATE_SCHEME) == 0) {
        stateCheck(decode);
        return true;
      } else if (TextUtils.indexOf(url, IMAGE_SCHEME) == 0) {
        imageAction(decode);
        return true;
      } else if (TextUtils.indexOf(url, AI_SCHEME) == 0) {
        askAi();
        return true;
      }

      return super.shouldOverrideUrlLoading(view, url);
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
      final String url = request.getUrl().toString();
      String decode = Uri.decode(url);

      if (TextUtils.indexOf(url, CALLBACK_SCHEME) == 0) {
        callback(decode);
        return true;
      } else if (TextUtils.indexOf(url, STATE_SCHEME) == 0) {
        stateCheck(decode);
        return true;
      } else if (TextUtils.indexOf(url, IMAGE_SCHEME) == 0) {
        imageAction(decode);
        return true;
      } else if (TextUtils.indexOf(url, AI_SCHEME) == 0) {
        askAi();
        return true;
      }
      return super.shouldOverrideUrlLoading(view, request);
    }
  }
}
