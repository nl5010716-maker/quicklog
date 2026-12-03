/**
 * Copyright (C) 2020 Wasabeef
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * See about document.execCommand: https://developer.mozilla.org/en-US/docs/Web/API/Document/execCommand
 */

var RE = {};

RE.currentSelection = {
    "startContainer": 0,
    "startOffset": 0,
    "endContainer": 0,
    "endOffset": 0};

RE.editor = document.getElementById('editor');

document.addEventListener("selectionchange", function() {
    RE.backuprange();
    RE.onSelectionChange();
});

// Initializations
// PATCH(QuickLog v2.2): 只回传「有变化」的短信号。
// 旧实现把【整篇正文】encodeURIComponent 后塞进 window.location.href 导航：
//  · 文档一长就是一个几十万字符的超长 URL，慢、且可能被系统截断/丢弃；
//  · 连续多次导航还会丢包，宿主拿到的正文会滞后。
// 宿主现在改为用 evaluateJavascript 直读 RE.editor.innerHTML 取正文（见 RichEditor.getHtmlAsync），
// 所以这里只需要通知「有变化，安排一次自动保存」即可。
RE.callback = function() {
    window.location.href = "re-callback://" + Date.now();
}

// PATCH(QuickLog v2.3): 输入时不再「每敲一个键就导航一次」。
// 原来 input 事件直接挂 RE.callback：等于每次按键都让 WebView 走一遍 re-callback:// 导航
// （shouldOverrideUrlLoading → 宿主排一次自动保存）。中文输入法组字时一秒能触发十几次，
// 纯属白跑；宿主本来就按 800ms 防抖保存，这里合并成「停手 300ms 再通知一次」，语义不变。
RE.cbTimer = null;
RE.scheduleCallback = function(delay) {
    if (RE.cbTimer) return;                 // 已经排过一次，别再排（尾沿节流）
    RE.cbTimer = setTimeout(function() {
        RE.cbTimer = null;
        RE.callback();
    }, delay || 300);
};

RE.setHtml = function(contents) {
    RE.editor.innerHTML = decodeURIComponent(contents.replace(/\+/g, '%20'));
}

// ===== PATCH(QuickLog v2.2): 可靠的整体灌入正文（分块传输） =====
// 为什么不用 RE.setHtml：宿主把整篇正文 URL 编码成一个 JS 字面量，中文会膨胀约 3 倍，
// 长文档容易拼出超长脚本；一旦失败就只剩空文档，用户看到「打开只有一条 / 整篇空白」。
// 改成宿主按块传（每块一小段、用 JSON 字符串转义），这里拼装后一次性写入，
// 并在同一个调用里顺手做完结构升级 —— 内容注入与升级不再有先后竞争。
RE._htmlParts = null;
RE.beginHtml = function(count) {
    RE._htmlParts = new Array(count);
}
RE.pushHtml = function(index, part) {
    if (!RE._htmlParts) RE._htmlParts = [];
    RE._htmlParts[index] = part;
}
RE.endHtml = function() {
    var html = RE._htmlParts ? RE._htmlParts.join('') : '';
    RE._htmlParts = null;
    RE.editor.innerHTML = html;
    // 注入完立刻升级结构（分组 / 行 div / 清旧分割线 / 图片占位 / 分割线），
    // 不依赖宿主另发一次调用，避免「升级跑在空文档上」。
    RE.upgradeDocument();
    return RE.editor.childNodes.length;
}

RE.getHtml = function() {
    return RE.editor.innerHTML;
}

RE.getText = function() {
    return RE.editor.innerText;
}

RE.setBaseTextColor = function(color) {
    RE.editor.style.color  = color;
}

RE.setBaseFontSize = function(size) {
    RE.editor.style.fontSize = size;
}

RE.setPadding = function(left, top, right, bottom) {
  RE.editor.style.paddingLeft = left;
  RE.editor.style.paddingTop = top;
  RE.editor.style.paddingRight = right;
  // PATCH(QuickLog v2.2): 底部 padding 交给 ensureBottomSpace（文末留白）管。
  // 若这里照旧写 16px，会把留白重置掉 —— 写到文末时那一行就又被常驻栏/面板挡住了。
  if (RE.ensureBottomSpace) RE.ensureBottomSpace(RE.bottomInset || 0, RE.bottomAlignTop);
  else RE.editor.style.paddingBottom = bottom;
}

RE.setBackgroundColor = function(color) {
    document.body.style.backgroundColor = color;
}

RE.setBackgroundImage = function(image) {
    RE.editor.style.backgroundImage = image;
}

RE.setWidth = function(size) {
    RE.editor.style.minWidth = size;
}

RE.setHeight = function(size) {
    RE.editor.style.height = size;
}

RE.setTextAlign = function(align) {
    RE.editor.style.textAlign = align;
}

RE.setVerticalAlign = function(align) {
    RE.editor.style.verticalAlign = align;
}

RE.setPlaceholder = function(placeholder) {
    RE.editor.setAttribute("placeholder", placeholder);
}

RE.setInputEnabled = function(inputEnabled) {
    RE.editor.contentEditable = String(inputEnabled);
}

RE.undo = function() {
    document.execCommand('undo', false, null);
}

RE.redo = function() {
    document.execCommand('redo', false, null);
}

// ===== PATCH(QuickLog): stored marks（pending format）层 =====
// 问题：document.queryCommandState()/queryCommandValue() 在折叠选区（只有光标、没选中文字）
// 下返回的是「光标所在处已有内容」的格式，而不是「接下来输入会用」的格式，所以工具栏永远
// 显示前一个字符的状态。做法参考 ProseMirror 的 storedMarks / Quill 的 active format：
// 折叠选区下由我们自己记住「刚点过的格式」，输入时交给浏览器 typing style 接续。
RE.pending = null;            // null 或 {bold:true, italic:true, underline:true, foreColor:'#FF3B30'}
RE.typing = false;            // 正在输入中（用于区分「输入引起的光标移动」和「用户主动移动光标」）
RE.syncSuppressedUntil = 0;   // 工具栏操作后的保护窗口，期间不丢弃 pending

RE.INLINE_CMDS = ['bold', 'italic', 'underline', 'strikeThrough'];

RE.toHex = function(c) {
    if (!c) return '';
    c = String(c).trim();
    if (c.charAt(0) === '#') return c.toUpperCase();
    var m = c.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/);
    if (!m) return '';
    function h(n) {
        var v = parseInt(n, 10).toString(16).toUpperCase();
        return v.length < 2 ? '0' + v : v;
    }
    return '#' + h(m[1]) + h(m[2]) + h(m[3]);
};

RE.isCollapsed = function() {
    var s = window.getSelection();
    return !!s && s.rangeCount > 0 && s.isCollapsed;
};

RE.readDomState = function() {
    var st = {};
    for (var i = 0; i < RE.INLINE_CMDS.length; i++) {
        st[RE.INLINE_CMDS[i]] = document.queryCommandState(RE.INLINE_CMDS[i]);
    }
    st.foreColor = RE.toHex(document.queryCommandValue('foreColor'));
    return st;
};

// 光标处「接下来会用什么格式」：DOM 状态打底，用户刚点过的格式覆盖上去。
// 只覆盖点过的那些键 —— 否则「先点红色、再点加粗」时会拿不到光标处真实的加粗状态，
// 按钮显示就会反。
RE.caretState = function() {
    var st = RE.readDomState();
    if (RE.pending) {
        for (var k in RE.pending) {
            if (RE.pending.hasOwnProperty(k)) st[k] = RE.pending[k];
        }
    }
    return st;
};

// 工具栏该显示的状态：折叠选区看「将输入的格式」，选中文本看选区的格式
RE.currentState = function() {
    return RE.isCollapsed() ? RE.caretState() : RE.readDomState();
};

RE.setPending = function(key, value) {
    if (!RE.isCollapsed()) {
        RE.pending = null;
        return;
    }
    if (!RE.pending) RE.pending = {};
    RE.pending[key] = value;
};

// 工具栏操作后短时间内不因为 selectionchange 丢弃 pending（execCommand 可能重建 DOM、
// 让选区 key 变化，误判成「用户移动了光标」）。
RE.suppressSync = function(ms) {
    RE.syncSuppressedUntil = Date.now() + (ms || 600);
};

// 粗体/斜体/下划线：折叠选区下 execCommand 本身就只是设置 typing style（不动文本），
// 所以「先执行、再把自己刚设的状态记进 pending」即可。
RE.toggleInline = function(cmd) {
    var on = RE.isCollapsed() ? !!RE.caretState()[cmd] : document.queryCommandState(cmd);
    document.execCommand(cmd, false, null);
    if (RE.isCollapsed()) {
        RE.setPending(cmd, !on);
    } else {
        RE.pending = null;
    }
    RE.suppressSync();
    RE.enabledEditingItems();
};

// 用户主动移动光标/选中文本时丢弃 pending，改读真实 DOM 状态；
// 输入引起的光标移动不清（浏览器 typing style 会接续同一格式）。
RE.onSelectionChange = function() {
    if (RE.typing) return;
    if (Date.now() < RE.syncSuppressedUntil) return;
    if (RE.pending) {
        RE.pending = null;
        RE.enabledEditingItems();
    }
};

RE.editor.addEventListener('beforeinput', function() { RE.typing = true; });
RE.editor.addEventListener('input', function() {
    setTimeout(function() { RE.typing = false; }, 0);
});
// ===== end PATCH(QuickLog) =====

// ===== PATCH(QuickLog v2.9.1): 格式锚点 —— 显示什么，下一个字就是什么 =====
//
// 用户的死结：点了大号红字，**回车换行后打出来的又是中号黑**，按钮却还显示大号红。
//
// v2.8.0 试过「回车后重贴 execCommand('fontSize')」，结果更糟 ——
// 内核在已有 <font> 上再执行一次会拆合节点，行盒被撑高、里面的字还是旧字号，
// 屏幕上就是「格子变大、字没变」。那一整块已删，别再捡回来。
//
// 现在的做法：**格式锚点**。
// 空行里放一个零宽字符，包进 `<font size=N [style=color]>`，
// 光标落在字符「之后、且仍在这个 font 内部」。之后输入的字就长在这层里 ——
// 字和行高一起变，不是只有格子变大。
//
// 两条纪律：
//  1. **折叠光标 + 空行 → 只放锚点，不调 execCommand**（execCommand 在空行上只会留下空气泡）。
//  2. **有选区 → 照旧 execCommand**（给选中的文字套格式，这条一直是对的）。
RE.wanted = { size: null, color: null };

/** 当前光标所在的行（优先 .ql-line，退回 .ql-entry） */
RE.anchorLine = function() {
    try {
        var sel = window.getSelection();
        if (!sel || !sel.rangeCount) return null;
        var n = sel.getRangeAt(0).startContainer;
        var l = RE.lineBlockOf(n);
        return l || RE.entryOf(n);
    } catch (e) {
        return null;
    }
};

/** 这一行除了零宽字符/空白还有没有内容 */
RE.lineBlank = function(line) {
    if (!line || line.nodeType !== 1) return false;
    var t = String(line.textContent || '').replace(/\u200B/g, '').trim();
    return t.length === 0;
};

/** 新日志那一行：时间戳之后还有没有内容（时间戳本身不算） */
RE.lineBlankAfterStamp = function(line) {
    if (!line || line.nodeType !== 1) return false;
    var raw = String(line.textContent || '').replace(/\u200B/g, '');
    var rest = raw.replace(/^\s*\[[^\]]*\]/, '').trim();
    return rest.length === 0;
};

/**
 * 在指定块里放锚点并定位光标。
 * @param block 目标块（通常是 .ql-line）
 */
RE.placeAnchor = function(block) {
    if (!block || block.nodeType !== 1) return;
    var w = RE.wanted;
    // 先清掉这个块里旧的锚点，避免叠加（叠两层会让字号忽大忽小）
    var old = block.querySelectorAll('font[data-ql-anchor]');
    for (var i = 0; i < old.length; i++) old[i].parentNode.removeChild(old[i]);

    var range = document.createRange();
    if (w.size === null && !w.color) {
        if (!block.firstChild) block.appendChild(document.createElement('br'));
        range.setStart(block, 0);
        range.collapse(true);
    } else {
        var f = document.createElement('font');
        if (w.size !== null) f.setAttribute('size', String(w.size));
        // 颜色用内联 style：不覆盖 style.css 的 font[size] 像素规则，也不走 execCommand
        if (w.color) f.style.color = w.color;
        f.setAttribute('data-ql-anchor', '1');
        var t = document.createTextNode('\u200B');
        f.appendChild(t);
        block.appendChild(f);
        range.setStart(t, 1);   // 关键：光标在零宽字符「之后」，仍在 font 内部
        range.collapse(true);
    }
    var sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
};

/** 宿主同步「我现在想要什么格式」：页面就绪、点胶囊、点色板时各调一次 */
RE.setWanted = function(size, color) {
    RE.wanted.size = (size === null || size === undefined) ? null : parseInt(size, 10);
    RE.wanted.color = color ? RE.toHex(color) : null;
    var l = RE.anchorLine();
    if (l && RE.lineBlank(l)) RE.placeAnchor(l);
};

/** 新条目（「log新日志」）末尾补锚点：时间戳之后那一截才该继承格式 */
RE.anchorNewEntry = function() {
    var entries = RE.editor.querySelectorAll('.ql-entry');
    if (!entries.length) return;
    var last = entries[entries.length - 1];
    var lines = last.querySelectorAll('.ql-line');
    var target = lines.length ? lines[lines.length - 1] : last;
    if (RE.lineBlankAfterStamp(target)) RE.placeAnchor(target);
};
// ===== end PATCH(QuickLog v2.9.1) =====


RE.setBold = function() {
    RE.toggleInline('bold');
}

RE.setItalic = function() {
    RE.toggleInline('italic');
}

RE.setSubscript = function() {
    document.execCommand('subscript', false, null);
}

RE.setSuperscript = function() {
    document.execCommand('superscript', false, null);
}

RE.setStrikeThrough = function() {
    RE.toggleInline('strikeThrough');
}

RE.setUnderline = function() {
    RE.toggleInline('underline');
}

RE.setBullets = function() {
    document.execCommand('insertUnorderedList', false, null);
}

RE.setNumbers = function() {
    document.execCommand('insertOrderedList', false, null);
}

RE.setTextColor = function(color) {
    RE.restorerange();
    var hex = RE.toHex(color);
    // v2.9.1：先记下「我要什么颜色」——空行的情况靠它重建锚点，不走 execCommand
    RE.wanted.color = hex || null;
    var line = RE.isCollapsed() ? RE.anchorLine() : null;
    if (line && RE.lineBlank(line)) {
        RE.placeAnchor(line);
    } else {
        document.execCommand("styleWithCSS", null, true);
        document.execCommand('foreColor', false, color);
        document.execCommand("styleWithCSS", null, false);
    }
    // PATCH(QuickLog): 记住「我刚点的颜色」，让色板立刻反映「下一个字会是什么颜色」
    RE.setPending('foreColor', hex);
    RE.suppressSync();
    RE.enabledEditingItems();
}

RE.setTextBackgroundColor = function(color) {
    RE.restorerange();
    document.execCommand("styleWithCSS", null, true);
    document.execCommand('hiliteColor', false, color);
    document.execCommand("styleWithCSS", null, false);
}

// PATCH(QuickLog): 字号三档 小 / 中 / 大 = <font size="2"> / "4" / "6"，
// 真实像素由 style.css 的 #editor font[size] 规则定（14 / 18 / 30px）。
//
// 走内核的 execCommand("fontSize") 是这套编辑器里唯一可靠的做法：
// 它把档位写进内核的 typing style，所以**折叠光标**（正常打字）下
// 接下来输入的每个字都自动带这一档，选中文字时则直接包 <font>。
// 无头浏览器实测：折叠光标设完再 insertText('A')，产出的是
// <font size="N">A</font>，computed font-size 随 N 变成 14 / 18 / 30px。
//
// v2.7.1 曾改成「内联 span + 零宽空格」，结果坏了：span 里只有一个零宽字符，
// 行盒被 font-size 撑高、后续输入的字却落到 span 外面，用户看到的就是
// 「字一点没变大，只是占的格子变大了」。原方案已删除，别再捡回来。
//
// 和 setTextColor 一样先 restorerange：点原生按钮会让 WebView 失焦，
// 不恢复选区 execCommand 就没有落点（表现是「点了没反应」）。
// 这里不碰 color、不碰 bold，字色和粗细都跟着上下文走。
RE.setFontSize = function(fontSize){
    RE.restorerange();
    // v2.9.1：记下档位。空行只放锚点，有选区才让内核去套（见文件头「格式锚点」那节）
    RE.wanted.size = parseInt(fontSize, 10);
    var line = RE.isCollapsed() ? RE.anchorLine() : null;
    if (line && RE.lineBlank(line)) {
        RE.placeAnchor(line);
    } else {
        document.execCommand("fontSize", false, fontSize);
    }
    RE.backuprange();
}

RE.setHeading = function(heading) {
    document.execCommand('formatBlock', false, '<h'+heading+'>');
}

RE.setIndent = function() {
    document.execCommand('indent', false, null);
}

RE.setOutdent = function() {
    document.execCommand('outdent', false, null);
}

RE.setJustifyLeft = function() {
    document.execCommand('justifyLeft', false, null);
}

RE.setJustifyCenter = function() {
    document.execCommand('justifyCenter', false, null);
}

RE.setJustifyRight = function() {
    document.execCommand('justifyRight', false, null);
}

RE.setBlockquote = function() {
    document.execCommand('formatBlock', false, '<blockquote>');
}

RE.insertImage = function(url, alt) {
    var html = '<img src="' + url + '" alt="' + alt + '" />';
    RE.insertHTML(html);
}

RE.insertImageW = function(url, alt, width) {
    var html = '<img src="' + url + '" alt="' + alt + '" width="' + width + '"/>';
    RE.insertHTML(html);
}

RE.insertImageWH = function(url, alt, width, height) {
    var html = '<img src="' + url + '" alt="' + alt + '" width="' + width + '" height="' + height +'"/>';
    RE.insertHTML(html);
}

RE.insertVideo = function(url, alt) {
    var html = '<video src="' + url + '" controls></video><br>';
    RE.insertHTML(html);
}

RE.insertVideoW = function(url, width) {
    var html = '<video src="' + url + '" width="' + width + '" controls></video><br>';
    RE.insertHTML(html);
}

RE.insertVideoWH = function(url, width, height) {
    var html = '<video src="' + url + '" width="' + width + '" height="' + height + '" controls></video><br>';
    RE.insertHTML(html);
}

RE.insertAudio = function(url, alt) {
    var html = '<audio src="' + url + '" controls></audio><br>';
    RE.insertHTML(html);
}

RE.insertYoutubeVideo = function(url) {
    var html = '<iframe width="100%" height="100%" src="' + url + '" frameborder="0" allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture" allowfullscreen></iframe><br>'
    RE.insertHTML(html);
}

RE.insertYoutubeVideoW = function(url, width) {
    var html = '<iframe width="' + width + '" src="' + url + '" frameborder="0" allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture" allowfullscreen></iframe><br>'
    RE.insertHTML(html);
}

RE.insertYoutubeVideoWH = function(url, width, height) {
    var html = '<iframe width="' + width + '" height="' + height + '" src="' + url + '" frameborder="0" allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture" allowfullscreen></iframe><br>'
    RE.insertHTML(html);
}

RE.insertHTML = function(html) {
    RE.restorerange();
    document.execCommand('insertHTML', false, html);
}

RE.insertLink = function(url, title) {
    RE.restorerange();
    var sel = document.getSelection();
    if (sel.toString().length == 0) {
        document.execCommand("insertHTML",false,"<a href='"+url+"'>"+title+"</a>");
    } else if (sel.rangeCount) {
       var el = document.createElement("a");
       el.setAttribute("href", url);
       el.setAttribute("title", title);

       var range = sel.getRangeAt(0).cloneRange();
       range.surroundContents(el);
       sel.removeAllRanges();
       sel.addRange(range);
   }
    RE.callback();
}

RE.setTodo = function(text) {
    var html = '<input type="checkbox" name="'+ text +'" value="'+ text +'"/> &nbsp;';
    document.execCommand('insertHTML', false, html);
}

RE.prepareInsert = function() {
    RE.backuprange();
}

RE.backuprange = function(){
    var selection = window.getSelection();
    if (selection.rangeCount > 0) {
      var range = selection.getRangeAt(0);
      RE.currentSelection = {
          "startContainer": range.startContainer,
          "startOffset": range.startOffset,
          "endContainer": range.endContainer,
          "endOffset": range.endOffset};
    }
}

RE.restorerange = function(){
    var selection = window.getSelection();
    selection.removeAllRanges();
    var sc = RE.currentSelection.startContainer;
    var ec = RE.currentSelection.endContainer;
    // PATCH(QuickLog): if no valid saved selection (e.g. editor never focused),
    // fall back to focusing at the end instead of failing on invalid containers.
    if (sc === 0 || sc === null || ec === 0 || ec === null ||
        !RE.editor.contains(sc) || !RE.editor.contains(ec)) {
      RE.focus();
      return;
    }
    try {
      var range = document.createRange();
      range.setStart(sc, RE.currentSelection.startOffset);
      range.setEnd(ec, RE.currentSelection.endOffset);
      selection.addRange(range);
    } catch (e) {
      RE.focus();
    }
}

RE.enabledEditingItems = function(e) {
    var items = [];
    // PATCH(QuickLog): 折叠选区下用 pending（我刚点的格式），而不是光标处旧内容的格式
    var st = RE.currentState();
    if (st.bold) {
        items.push('bold');
    }
    if (st.italic) {
        items.push('italic');
    }
    if (document.queryCommandState('subscript')) {
        items.push('subscript');
    }
    if (document.queryCommandState('superscript')) {
        items.push('superscript');
    }
    if (st.strikeThrough) {
        items.push('strikeThrough');
    }
    if (st.underline) {
        items.push('underline');
    }
    if (document.queryCommandState('insertOrderedList')) {
        items.push('orderedList');
    }
    if (document.queryCommandState('insertUnorderedList')) {
        items.push('unorderedList');
    }
    if (document.queryCommandState('justifyCenter')) {
        items.push('justifyCenter');
    }
    if (document.queryCommandState('justifyFull')) {
        items.push('justifyFull');
    }
    if (document.queryCommandState('justifyLeft')) {
        items.push('justifyLeft');
    }
    if (document.queryCommandState('justifyRight')) {
        items.push('justifyRight');
    }
    if (document.queryCommandState('insertHorizontalRule')) {
        items.push('horizontalRule');
    }
    var formatBlock = document.queryCommandValue('formatBlock');
    if (formatBlock.length > 0) {
        items.push(formatBlock);
    }
    // PATCH(QuickLog): 回传「下一个字会用」的颜色，供色板标蓝圈
    if (st.foreColor) {
        items.push('color:' + st.foreColor);
    }

    window.location.href = "re-state://" + encodeURI(items.join(','));
}

RE.focus = function() {
    var range = document.createRange();
    range.selectNodeContents(RE.editor);
    range.collapse(false);
    var selection = window.getSelection();
    selection.removeAllRanges();
    selection.addRange(range);
    RE.editor.focus();
}

RE.blurFocus = function() {
    RE.editor.blur();
}

RE.removeFormat = function() {
    document.execCommand('removeFormat', false, null);
}

// Event Listeners
// PATCH(QuickLog v2.3): 改成节流通知；输入法组字期间完全不通知（组字结束那次 input 会补上）
RE.editor.addEventListener("input", function(e) {
    if (e && e.isComposing) return;
    RE.scheduleCallback(300);
});
RE.editor.addEventListener("keyup", function(e) {
    var KEY_LEFT = 37, KEY_RIGHT = 39;
    if (e.which == KEY_LEFT || e.which == KEY_RIGHT) {
        RE.enabledEditingItems(e);
    }
});
RE.editor.addEventListener("click", RE.enabledEditingItems);

// ===== PATCH(QuickLog): 图片长按再编辑 =====
// 上游 wasabeef 的 rich_editor.js 是从 ZSSRichTextEditor(MIT) 改编来的，改编时把「点图片再编辑」
// 那一整套删掉了。这里按 ZSS 的 currentEditingImage / updateImage 思路补回来（去掉 jQuery 依赖）。
RE.currentEditingImage = null;
RE.imagePressTimer = null;
RE.IMAGE_LONG_PRESS_MS = 450;

RE.highlightImage = function(img) {
    var all = RE.editor.querySelectorAll('img');
    for (var i = 0; i < all.length; i++) {
        all[i].classList.remove('ql-img-active');
    }
    if (img) img.classList.add('ql-img-active');
};

RE.clearImageSelection = function() {
    RE.currentEditingImage = null;
    RE.highlightImage(null);
};

RE.cancelImagePress = function() {
    if (RE.imagePressTimer) {
        clearTimeout(RE.imagePressTimer);
        RE.imagePressTimer = null;
    }
};

// 回传原生：re-image://{action, src, percent, float}
RE.notifyImage = function(action, src, percent, floatMode) {
    var payload = {action: action, src: src || '', percent: percent || '', float: floatMode || ''};
    window.location.href = "re-image://" + encodeURIComponent(JSON.stringify(payload));
};

RE.imagePercent = function(img) {
    if (!img) return '';
    var s = (img.style && img.style.width) ? img.style.width : '';
    if (s && s.indexOf('%') > 0) return s;
    var w = img.getAttribute('width');
    return w ? w : '';
};

RE.editor.addEventListener('touchstart', function(e) {
    var t = e.target;
    if (!t || t.tagName !== 'IMG') return;
    var img = t;
    RE.cancelImagePress();
    RE.imagePressTimer = setTimeout(function() {
        RE.imagePressTimer = null;
        RE.currentEditingImage = img;
        RE.highlightImage(img);
        // 图片可能是 data URI，不能把整段 base64 塞进回调 URL；宿主只用到 action/宽度/排版
        RE.notifyImage('open', img.getAttribute('data-file-src') || '', RE.imagePercent(img), RE.imageFloat(img));
    }, RE.IMAGE_LONG_PRESS_MS);
}, {passive: true});

RE.editor.addEventListener('touchmove', RE.cancelImagePress, {passive: true});
RE.editor.addEventListener('touchend', RE.cancelImagePress, {passive: true});
RE.editor.addEventListener('touchcancel', RE.cancelImagePress, {passive: true});

// 点正文空白处取消图片选中
RE.editor.addEventListener('click', function(e) {
    if (e.target && e.target.tagName === 'IMG') return;
    RE.clearImageSelection();
});

// 换图（对应 ZSS 的 zss_editor.updateImage）
RE.updateImage = function(src, alt, fileSrc) {
    var img = RE.currentEditingImage;
    if (!img) return false;
    img.setAttribute('src', src);
    if (fileSrc !== undefined && fileSrc !== null && fileSrc !== '') {
        img.setAttribute('data-file-src', fileSrc);
    }
    if (alt !== undefined && alt !== null) {
        img.setAttribute('alt', alt);
    }
    RE.refreshFloatImage(img);
    RE.callback();
    return true;
};

// 改显示宽度（预设档位，如 '50%'）
RE.setImageWidth = function(percent) {
    var img = RE.currentEditingImage;
    if (!img) return false;
    img.style.width = percent;
    img.style.height = 'auto';
    img.removeAttribute('width');
    img.removeAttribute('height');
    RE.refreshFloatImage(img);
    RE.callback();
    return true;
};

// 换图后同步原始像素尺寸（导出 Word 时要按长宽比算高）
RE.setImageNaturalSize = function(w, h) {
    var img = RE.currentEditingImage;
    if (!img) return false;
    if (w) img.setAttribute('data-ow', w);
    if (h) img.setAttribute('data-oh', h);
    return true;
};

RE.removeCurrentImage = function() {
    var img = RE.currentEditingImage;
    if (!img) return false;
    if (img.parentNode) img.parentNode.removeChild(img);
    RE.currentEditingImage = null;
    RE.callback();
    return true;
};
// ===== end PATCH(QuickLog) =====

// ===== PATCH(QuickLog): 杂志式图文环绕（靠左 / 靠右 / 独占一行） =====
// 靠左、靠右 = CSS float：文字天然贴着图片绕排，图片多高就绕几行，回车也能继续在旁边写。
// 独占一行 = display:block：图片自己一行，文字只在下方（原 v1.x 行为）。
// 识别统一用 data-float 属性（比 class 更不容易被浏览器改写丢掉）。
RE.imageFloat = function(img) {
    if (!img) return '';
    var v = img.getAttribute('data-float');
    if (v === 'left' || v === 'right' || v === 'none') return v;
    if (img.classList.contains('ql-fl')) return 'left';
    if (img.classList.contains('ql-fr')) return 'right';
    if (img.classList.contains('ql-own')) return 'none';
    return '';
};

RE.isFloatImage = function(img) {
    var m = RE.imageFloat(img);
    return m === 'left' || m === 'right';
};

// 把一张图切到某个排版模式（内联样式 + data-float，双保险）
RE.applyImageFloat = function(img, mode) {
    if (!img) return;
    img.classList.remove('ql-fl');
    img.classList.remove('ql-fr');
    img.classList.remove('ql-own');
    img.style.float = '';
    img.style.display = '';
    img.style.marginTop = '';
    img.style.marginRight = '';
    img.style.marginBottom = '';
    img.style.marginLeft = '';
    if (mode === 'left') {
        img.setAttribute('data-float', 'left');
        img.classList.add('ql-fl');
        img.style.float = 'left';
        img.style.marginTop = '3px';
        img.style.marginRight = '12px';
        img.style.marginBottom = RE.FLOAT_BASE_MARGIN + 'px';
        img.style.marginLeft = '0';
    } else if (mode === 'right') {
        img.setAttribute('data-float', 'right');
        img.classList.add('ql-fr');
        img.style.float = 'right';
        img.style.marginTop = '3px';
        img.style.marginRight = '0';
        img.style.marginBottom = RE.FLOAT_BASE_MARGIN + 'px';
        img.style.marginLeft = '12px';
    } else {
        img.setAttribute('data-float', 'none');
        img.classList.add('ql-own');
        img.style.display = 'block';
        img.style.marginTop = '6px';
        img.style.marginBottom = '8px';
    }
    if (RE.isFloatImage(img)) RE.refreshFloatImage(img);
};

RE.setImageFloat = function(mode) {
    var img = RE.currentEditingImage;
    if (!img) return false;
    RE.applyImageFloat(img, mode || 'none');
    RE.callback();
    return true;
};

// 图片按行高占位：量出图片实际高度占几行字（向上取整、最少 5 行），
// 用 margin-bottom 把不足的行数撑开，保证图片旁边始终有足量行可以写字。
RE.FLOAT_MIN_LINES = 5;
RE.FLOAT_BASE_MARGIN = 6; // 与 applyImageFloat 里靠左/靠右的 margin-bottom 一致

RE.refreshFloatImage = function(img) {
    if (!img || !RE.isFloatImage(img)) return;
    var apply = function() {
        var h = img.getBoundingClientRect().height;
        if (h <= 0) return;
        var fs = parseFloat(window.getComputedStyle(RE.editor).fontSize) || 17;
        var lineH = fs * 1.5; // 与 style.css 的 line-height 一致
        var lines = Math.max(RE.FLOAT_MIN_LINES, Math.ceil(h / lineH));
        var extra = lines * lineH - h;
        if (extra < 0) extra = 0;
        img.style.marginBottom = (RE.FLOAT_BASE_MARGIN + Math.round(extra)) + 'px';
    };
    if (img.complete && img.naturalHeight > 0) {
        apply();
    } else {
        img.addEventListener('load', apply, {once: true});
    }
};

RE.adjustFloatMargins = function() {
    var imgs = RE.editor.querySelectorAll('img');
    for (var i = 0; i < imgs.length; i++) {
        if (RE.isFloatImage(imgs[i])) RE.refreshFloatImage(imgs[i]);
    }
};

// 旧数据的图片只带 class（ql-fl/ql-fr），补上 data-float 与内联样式
RE.normalizeImages = function() {
    var imgs = RE.editor.querySelectorAll('img');
    for (var i = 0; i < imgs.length; i++) {
        var img = imgs[i];
        if (!img.getAttribute('data-float')) {
            if (img.classList.contains('ql-fl')) RE.applyImageFloat(img, 'left');
            else if (img.classList.contains('ql-fr')) RE.applyImageFloat(img, 'right');
        }
    }
};

// ---- 插到光标处，但保证「另起一行」，绝不把上面的文字（时间戳）挤走 ----
// float 图片会让「一整行」的文字为它让位：若直接插在时间戳那一行，时间戳会被顶到图片右边。
// 所以只要光标左边这一行已经有内容，就先补一个 <br> 再插图片。
RE.lineBlockOf = function(node) {
    var n = node;
    while (n && n !== RE.editor) {
        var parent = n.parentNode;
        if (!parent) return null;
        if (parent === RE.editor) return n;
        if (parent.classList && parent.classList.contains('ql-entry')) {
            if (n.nodeType === 1 && (n.tagName === 'DIV' || n.tagName === 'P')) return n;
            return parent;
        }
        n = parent;
    }
    return null;
};

RE.caretLineHasContent = function() {
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0) return false;
    var range = sel.getRangeAt(0);
    var line = RE.lineBlockOf(range.startContainer);
    if (!line) return false;
    try {
        var r = document.createRange();
        r.selectNodeContents(line);
        r.setEnd(range.startContainer, range.startOffset);
        return r.toString().replace(/[\s\u200B]/g, '').length > 0;
    } catch (e) {
        return false;
    }
};

// 手动把 HTML 片段插到光标处（比 execCommand('insertHTML') 可控，光标能精确落到末尾）
RE.insertFragmentAtCaret = function(html) {
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0) {
        RE.editor.insertAdjacentHTML('beforeend', html);
        return;
    }
    var range = sel.getRangeAt(0);
    range.deleteContents();
    var tmp = document.createElement('div');
    tmp.innerHTML = html;
    var frag = document.createDocumentFragment();
    var last = null;
    while (tmp.firstChild) {
        last = tmp.firstChild;
        frag.appendChild(last);
    }
    range.insertNode(frag);
    if (last) {
        var r2 = document.createRange();
        try {
            r2.setStartAfter(last);
        } catch (e) {
            r2.selectNodeContents(last);
        }
        r2.collapse(true);
        sel.removeAllRanges();
        sel.addRange(r2);
    }
};

// 插入一张新图：必要时先换行 → 插到光标处 → 按行高占位
RE.insertImageAtCaret = function(html) {
    RE.restorerange(); // 从相册选图回来时选区可能已丢，这里恢复；实在没有就落到文末
    var br = RE.caretLineHasContent() ? '<br>' : '';
    RE.insertFragmentAtCaret(br + html);
    RE.adjustFloatMargins();
    RE.callback();
};
// ===== end PATCH(QuickLog) =====

// ===== PATCH(QuickLog): 日志条目容器化 + 行 div（保证回车不跑出容器） =====
// 每条日志包进 div.ql-entry（flow-root BFC）：
//  · 浮动图片被关在自己的日志里，再高也不会串到别的日期；
//  · 条目内每一行包成 div（行块）：按回车时浏览器会在「条目内部」新建同级行块，
//    光标不会跳出条目、跑到图片下方，所以能一直贴着图片往下写。
// 旧文档启动时自动迁移结构，只动结构不动内容。
RE.TIMESTAMP_RE = /^\s*\[[A-Za-z]{3}\s+\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\]/;

RE.groupEntries = function() {
    var node = RE.editor.firstChild;
    var cur = null;
    while (node) {
        var next = node.nextSibling;
        var isEntry = node.nodeType === 1 && node.classList.contains('ql-entry');
        if (isEntry) {
            cur = node; // 已经是条目容器，后续内容继续归到它
        } else {
            var startsEntry = node.nodeType === 1 && RE.TIMESTAMP_RE.test(node.textContent || '');
            if (startsEntry) {
                cur = document.createElement('div');
                cur.className = 'ql-entry';
                RE.editor.insertBefore(cur, node);
            }
            if (cur) cur.appendChild(node);
        }
        node = next;
    }
};

RE.normalizeLineDivs = function() {
    var entries = RE.editor.querySelectorAll('.ql-entry');
    for (var e = 0; e < entries.length; e++) {
        var entry = entries[e];
        var hasBlock = false;
        for (var c = 0; c < entry.children.length; c++) {
            var t = entry.children[c].tagName;
            if (t === 'DIV' || t === 'P') { hasBlock = true; break; }
        }
        if (hasBlock || !entry.firstChild) continue;
        var div = document.createElement('div');
        div.className = 'ql-line';
        while (entry.firstChild) div.appendChild(entry.firstChild);
        entry.appendChild(div);
    }
};

// 清掉旧版本写进正文里的 hr 分割线（新版改成派生式显示线，不再存节点）
RE.removeOldDividers = function() {
    var hrs = RE.editor.querySelectorAll('hr.ql-div');
    for (var i = 0; i < hrs.length; i++) {
        if (hrs[i].parentNode) hrs[i].parentNode.removeChild(hrs[i]);
    }
};

// ---- 分割线是「派生」的：每条以【标准灰色时间戳】开头的日志，上方就有一条淡色线 ----
RE.TIMESTAMP_TEXT_RE = /^\s*\[[A-Za-z]{3}\s+\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\]/;

// 取日志块开头那串文本的显示颜色
RE.leadingTextColor = function(el) {
    var walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
    var n;
    while ((n = walker.nextNode())) {
        if (n.nodeValue && n.nodeValue.replace(/[\s\u200B]/g, '').length > 0) {
            var p = n.parentNode;
            if (p && p.nodeType === 1) return window.getComputedStyle(p).color;
            return '';
        }
    }
    return '';
};

// 灰色判定：RGB 三通道接近且亮度落在中灰区间
RE.isGrayColor = function(c) {
    var m = /rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/.exec(c || '');
    if (!m) return false;
    var r = +m[1], g = +m[2], b = +m[3];
    var mx = Math.max(r, g, b), mn = Math.min(r, g, b);
    return (mx - mn) <= 26 && r >= 90 && r <= 220;
};

RE.isLogBlock = function(el) {
    if (!el || el.nodeType !== 1) return false;
    if (el.tagName === 'HR') return false;
    var t = (el.textContent || '').replace(/\u200B/g, '');
    if (!RE.TIMESTAMP_TEXT_RE.test(t)) return false;
    return RE.isGrayColor(RE.leadingTextColor(el));
};

// 给符合条件的日志块打 ql-log（CSS 用它画上方那条线）；
// 不符合的（时间戳被改、日志被删干净）自动撤掉，线随之消失。
RE.refreshDividers = function() {
    RE.removeOldDividers();
    var kids = RE.editor.children;
    for (var i = 0; i < kids.length; i++) {
        var k = kids[i];
        if (k.tagName === 'HR') continue;
        if (RE.isLogBlock(k)) {
            if (!k.classList.contains('ql-log')) k.classList.add('ql-log');
        } else if (k.classList.contains('ql-log')) {
            k.classList.remove('ql-log');
        }
    }
};

// 文档升级：分组 → 补行 div → 清旧 hr → 刷新分割线 → 图片按行占位
RE.upgradeDocument = function() {
    RE.groupEntries();
    RE.normalizeLineDivs();
    RE.removeOldDividers();
    RE.normalizeImages();
    RE.refreshDividers();
    RE.adjustFloatMargins();
    RE.callback();
};

// 「log新日志」：新条目永远追加到文档末尾（不劈开已有日志），光标落到新条目里
RE.appendEntry = function(html) {
    RE._appendEntry(html);
    RE.focus();
    // v2.9.1：新条目里也给一个格式锚点（时间戳之后那一截），
    // 否则「点大号 → 记一条 → 直接打字」还是中号黑
    RE.anchorNewEntry();
    RE.refreshDividers();
    RE.callback();
};

// 从待办面板加一条：同样追加到文末，但**不动光标、不抢焦点** ——
// 那时用户正在面板的输入框里打字，把焦点/选区拉到文末只会坏事。
RE.appendEntryQuiet = function(html) {
    RE._appendEntry(html);
    RE.refreshDividers();
    RE.adjustFloatMargins();
    RE.callback();
};

RE._appendEntry = function(html) {
    var tmp = document.createElement('div');
    tmp.innerHTML = html;
    while (tmp.firstChild) {
        RE.editor.appendChild(tmp.firstChild);
    }
};
// ===== end PATCH(QuickLog) =====

// ===== PATCH(QuickLog v2.2): 分割线显隐/颜色（走宿主设置，只改显示不动数据） =====
RE.setDividerEnabled = function(on) {
    if (on) document.body.classList.remove('ql-nodiv');
    else document.body.classList.add('ql-nodiv');
    RE.refreshDividers();
};

RE.setDividerColor = function(color) {
    document.documentElement.style.setProperty('--ql-div-color', color);
};
// ===== end PATCH(QuickLog) =====

// ===== PATCH(QuickLog): 输入后维护分割线 + 光标跟随 =====
//
// 「光标可见」这件事在 WebView 里必须自己管：编辑器是 display:table 布局，
// WebView 自带的「把光标滚进可视区」经常不触发；而底部的常驻栏 / 键盘 / 工具面板
// 又会盖住屏幕下半部分 —— 不主动修正，正在写的那一行就看不见。
//
// v2.3 重写（修「拉开工具面板后编辑区一片空白」）：
//  · 滚动只有一个入口 scrollCaretIntoView —— 旧版还同时用 window.scrollTo(scrollHeight)，
//    那条会一路滚到文档最底、把正文顶出可视区，是「空白」的直接原因；
//  · 文末留白按需给：日常只留一点（滚到文末几乎不见空白），
//    需要把光标顶到上沿时才给足半屏多 —— 留白是「能往上滚」的物理前提，不白给；
//  · alignTop=true 时把光标行对齐到可视区上沿附近，保证「正在写的那一行」一定看得到，
//    且下方还留出续写空间；可视区被压得极小时（键盘 + 面板同时出现）自动退化为该模式。
RE.divTimer = null;
RE.followTimer = null;
/** 底部需要让出多少像素（由宿主按「常驻栏 / 工具面板」高度设置） */
RE.bottomInset = 0;
/** 是否需要在滚动时把光标行顶到可视区上沿（工具面板/键盘占了下半屏时为 true） */
RE.bottomAlignTop = false;

/** 取当前文档真正的滚动容器 */
RE.docScroller = function() {
    return document.scrollingElement || document.documentElement || document.body;
}

/** 文档还能往下滚多少像素（html / body 谁在滚就取谁，避免判断错对象） */
RE.scrollMax = function() {
    var m = 0;
    var de = document.documentElement, bd = document.body;
    if (de) m = Math.max(m, de.scrollHeight - de.clientHeight);
    if (bd) m = Math.max(m, bd.scrollHeight - bd.clientHeight);
    return Math.max(0, m);
}

/** 把文档滚到指定位置（clamp 到合法范围；html/body 都设一遍，谁生效算谁） */
RE.setScrollTop = function(top) {
    var max = RE.scrollMax();
    var v = Math.min(max, Math.max(0, Math.round(top)));
    var se = RE.docScroller();
    se.scrollTop = v;
    if (document.documentElement && document.documentElement !== se) document.documentElement.scrollTop = v;
    if (document.body && document.body !== se) document.body.scrollTop = v;
    return v;
}

/**
 * 把「光标当前行」滚进可视区。
 *
 * alignTop = true  → 把光标行对齐到可视区**上沿附近**（底部被键盘 / 工具面板占用的场景，
 *                     保证正在写的那一行一定看得见，下方还能看到续写空间）
 * alignTop = false → 最小滚动：只在光标被下方挡住 / 跑到上方看不见时才修
 * 省略 alignTop 时沿用宿主最近一次设定的 RE.bottomAlignTop（输入跟随用）。
 *
 * 返回是否发生了滚动。
 */
RE.scrollCaretIntoView = function(insetBottom, alignTop) {
    try {
        RE.animScrollToken++;              // 立即定位优先：正在跑的平滑动画让位
        var inset = insetBottom || 0;
        if (typeof alignTop === 'undefined' || alignTop === null) alignTop = RE.bottomAlignTop;
        // 留白还没建立（首次进来）时先补一次，否则没有可滚空间
        if (!RE.editor.style.paddingBottom) RE.ensureBottomSpace(inset, alignTop);

        var vh = window.innerHeight;
        // 可视区几乎被占满（键盘 + 高面板同时出现）：滚了也白滚，直接放弃，
        // 免得把内容推到奇怪的位置
        if (vh - inset < 40) return false;

        var rect = RE.caretRect();
        if (!rect) return false;

        var topPad = Math.round(vh * 0.05) + 8;          // 距顶部留一点，不贴死
        var topLimit = topPad;
        var bottomLimit = vh - inset - 12;
        // 可视区被压得很小时（键盘 + 工具面板同时出现），bottomLimit 会贴近 topLimit，
        // 此时「最小滚动」无解 —— 一律退化为「顶到上沿」。
        var cramped = bottomLimit <= topLimit + 8;

        var dy = 0;
        if (alignTop || cramped) {
            dy = rect.top - topLimit;                    // 光标行移到上沿附近
        } else {
            if (rect.bottom > bottomLimit) dy = rect.bottom - bottomLimit;   // 光标在下方被挡
            else if (rect.top < topLimit) dy = rect.top - topLimit;          // 光标跑到上方看不见
        }
        if (Math.abs(dy) < 6) return false;              // 差得很少就不动，免得抖

        var se = RE.docScroller();
        var before = se.scrollTop;
        RE.setScrollTop(before + dy);
        return se.scrollTop !== before;
    } catch (e) {
        return false; // 定位失败不影响输入
    }
}

/**
 * 「文末留白」：光标能被顶上去的**物理前提**。
 * 正文末尾之后没有空白的话，文档就滚不动了，正在写的那一行只能贴在屏幕最底下
 * （于是被常驻栏 / 键盘 / 面板挡住）。
 * 这只是显示层的内边距，不进正文（保存的是 RE.editor.innerHTML）。
 *
 * needTopAlign = true 时给足量（够把光标顶到上沿）；否则只给一点，滚到文末几乎不见空白。
 *
 * 上限 clamp 到「视口高 - 让位高度」：再多就是纯粹的空白 —— 正文末尾之后不可能
 * 需要比一屏还多的留白，多给只会让「滚到底」露出大片白。
 */
RE.ensureBottomSpace = function(inset, needTopAlign) {
    if (!RE.editor) return;
    var base = inset || 0;
    var vh = window.innerHeight;
    var raw = Math.round(vh * (needTopAlign ? 0.62 : 0.22));
    var cap = Math.max(0, vh - base - 24);     // 留白再多也顶不出「一屏」
    var want = base + Math.min(raw, cap) + 24;
    var cur = parseInt(RE.editor.style.paddingBottom || '', 10);
    if (!cur || isNaN(cur)) cur = 0;
    if (Math.abs(cur - want) <= 8) return;
    if (want < cur) {
        // 缩留白会让文档变短；如果此刻已经贴着底部，浏览器会把 scrollTop 往回 clamp，
        // 屏幕上的内容就「往下一跳」。这种时候先不缩，等有空间再缩（下次输入会再试）。
        var se = RE.docScroller();
        var newMax = Math.max(0, RE.scrollMax() - (cur - want));
        if (se.scrollTop > newMax) return;
    }
    RE.editor.style.paddingBottom = want + 'px';
}

/**
 * 宿主设定「底部要让位多少」（常驻栏 / 工具面板高度）以及「要不要把光标顶到上沿」，
 * 并据此重建文末留白。留白变了要立刻重定位一次光标 —— 否则留白缩小后
 * scrollTop 可能越界，内容会飘。
 */
RE.setBottomInset = function(px, alignTop) {
    RE.bottomInset = px || 0;
    RE.bottomAlignTop = !!alignTop;
    RE.ensureBottomSpace(RE.bottomInset, RE.bottomAlignTop);
}

// ===== PATCH(QuickLog): 键盘弹起时平滑跟随（v2.3 第三轮） =====
//
// 旧做法：WebView 一变矮就把光标行「顶到上沿」，还是一步跳到位 ——
// 用户的反馈是「会跳一下，然后一下子反应不过来去哪了」。
//
// 新规则（照用户说的来）：
//   · 光标被键盘盖住 → 内容平滑上移「刚好一个键盘高度」，有缓动、看得见过程；
//   · 光标还在可视区里 → 一动不动。
// 键盘高度不靠宿主传像素（px 与 CSS px 差一个密度就会滚过头），
// 直接用「变矮前后的视口高度差」在 JS 里量，单位天然一致。
RE.lastVh = window.innerHeight || 0;
RE.viewportTimer = null;
/** 宿主拉起了压在正文上的浮层（待办面板）时为 true：那时的高度变化别当成键盘 */
RE.suppressFollow = false;
/** 滚动动画的令牌：新的滚动/用户触摸一来自增，旧动画立刻收手 */
RE.animScrollToken = 0;

/** 视口尺寸变矮/变高后的统一判断。resize 事件和宿主布局回调都会进来，重复调用无副作用 */
RE.viewportCheck = function() {
    var newVh = window.innerHeight;
    if (!newVh) return;
    var oldVh = RE.lastVh;
    RE.lastVh = newVh;                 // 先记下，即使这次不处理也不能丢基线
    if (!oldVh || Math.abs(newVh - oldVh) < 2) return;
    if (RE.suppressFollow) return;
    if (newVh > oldVh) {
        // 变高 = 键盘收起：只把「为滚动临时加大的留白」收回去（内部会避免 clamp 跳变）
        RE.ensureBottomSpace(RE.bottomInset, false);
        return;
    }
    var lost = oldVh - newVh;
    if (lost < oldVh * 0.2) return;          // 掉得少：搜索栏之类的小面板，不当键盘
    if (!document.hasFocus()) return;        // 正文没焦点（比如正在待办面板里打字）
    RE.followKeyboard(lost);
};

window.addEventListener('resize', function() {
    if (RE.viewportTimer) clearTimeout(RE.viewportTimer);
    RE.viewportTimer = setTimeout(function() {
        RE.viewportTimer = null;
        RE.viewportCheck();
    }, 130);
});

/** 键盘占掉 kb（CSS px）：只有光标真被盖住才动，且最多挪一个键盘高度 */
RE.followKeyboard = function(kb) {
    try {
        var vh = window.innerHeight;
        var rect = RE.caretRect();
        if (!rect) return false;
        if (rect.bottom <= vh - 6) return false;      // 没被盖住 → 原地不动

        var margin = Math.round(vh * 0.06);           // 露出来后离键盘边留一点
        var need = Math.round(rect.bottom - vh + margin);   // 刚好露出来需要滚多少
        // 「往上平移一个键盘高度」是上限：光标只在盖住区域边缘时，只挪够用的那点，
        // 不为了凑高度把整屏内容甩上去
        var dy = Math.max(margin, Math.min(need, Math.round(kb) + margin));

        var room = RE.scrollMax() - RE.scrollTopNow();
        if (room < dy + 8) RE.ensureSpaceForScroll(dy);   // 在文末时先补可滚空间
        return RE.animateScrollBy(dy, 260);
    } catch (e) {
        return false;
    }
};

/** 当前真实滚动位置：html / body / scrollingElement 谁在滚取谁（编辑器是 body 在滚） */
RE.scrollTopNow = function() {
    var v = 0, de = document.documentElement, bd = document.body;
    if (de && de.scrollTop > v) v = de.scrollTop;
    if (bd && bd.scrollTop > v) v = bd.scrollTop;
    var se = RE.docScroller();
    if (se && se.scrollTop > v) v = se.scrollTop;
    return v;
};

/** 临时把文末留白加到「够往上滚 kb」；键盘收起时 viewportCheck 会自动缩回去 */
RE.ensureSpaceForScroll = function(kb) {
    if (!RE.editor) return;
    var cur = parseInt(RE.editor.style.paddingBottom || '', 10) || 0;
    var need = Math.round(kb) + Math.round(window.innerHeight * 0.12) + (RE.bottomInset || 0);
    if (need > cur + 4) RE.editor.style.paddingBottom = need + 'px';
};

/** 平滑滚动（rAF + easeOutCubic）；被新的滚动或用户触摸接管时立刻让位 */
RE.animateScrollBy = function(dy, duration) {
    var from = RE.scrollTopNow();
    var to = Math.min(RE.scrollMax(), Math.max(0, Math.round(from + dy)));
    if (Math.abs(to - from) < 2) return false;
    var token = ++RE.animScrollToken;
    var t0 = 0;
    var dur = duration || 240;
    function step(ts) {
        if (token !== RE.animScrollToken) return;
        if (!t0) t0 = ts;
        var p = Math.min(1, (ts - t0) / dur);
        var e = 1 - Math.pow(1 - p, 3);               // 先快后慢，收尾轻
        RE.setScrollTop(from + (to - from) * e);
        if (p < 1) requestAnimationFrame(step);
    }
    requestAnimationFrame(step);
    return true;
};

// 手指一碰就停：别跟用户的滑动抢方向盘
RE.editor.addEventListener('touchstart', function() {
    RE.animScrollToken++;
}, {passive: true});

// 取「光标当前行」的位置；折叠光标 / 空行拿不到 rect 时逐级退让，保证总能拿到一个可用位置
RE.caretRect = function() {
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0) return null;
    var range = sel.getRangeAt(0);
    var rect = range.getBoundingClientRect();
    if (rect && (rect.height > 0 || rect.width > 0)) return rect;

    var node = range.startContainer;
    var line = RE.lineBlockOf(node);
    if (!line) {
        if (node === RE.editor) line = RE.editor.lastElementChild;   // 光标在编辑根上（如刚到文末）
        else if (node && node.nodeType === 1) line = node;
    }
    if (line && line.getBoundingClientRect) {
        var r2 = line.getBoundingClientRect();
        if (r2 && (r2.height > 0 || r2.width > 0)) return r2;
    }
    return null;
}

RE.editor.addEventListener('input', function(e) {
    if (e && e.isComposing) return;
    if (RE.divTimer) clearTimeout(RE.divTimer);
    RE.divTimer = setTimeout(function() {
        RE.divTimer = null;
        RE.refreshDividers();
    }, 250);
    // 光标跟随：等浏览器完成本行重排后再滚（回车、换行、长文输入都靠它）
    if (RE.followTimer) clearTimeout(RE.followTimer);
    RE.followTimer = setTimeout(function() {
        RE.followTimer = null;
        RE.scrollCaretIntoView(RE.bottomInset);
    }, 30);
});
// 回车另起一行时浏览器通常不滚动，这里补一次
RE.editor.addEventListener('keyup', function(e) {
    if (!e) return;
    if (e.keyCode === 13 || e.which === 13) {
        setTimeout(function() { RE.scrollCaretIntoView(RE.bottomInset); }, 30);
    }
});
// ===== end PATCH(QuickLog) =====

// ===== PATCH(QuickLog): 回车换行留在条目内（保证能贴着图片继续往下写） =====
// 浏览器默认可能在编辑根下新建块，那样光标会跳出 .ql-entry，掉到图片下方。
// 这里自己插一个同级「行块」：内容留在条目里，float 图片的绕排影响也延续下来。
RE.entryOf = function(node) {
    var n = node;
    while (n && n !== RE.editor) {
        if (n.nodeType === 1 && n.classList && n.classList.contains('ql-entry')) return n;
        n = n.parentNode;
    }
    return null;
};

RE.insertLineInEntry = function() {
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0) return false;
    var range = sel.getRangeAt(0);
    var line = RE.lineBlockOf(range.startContainer);
    if (!line || line.nodeType !== 1) return false;
    var entry = RE.entryOf(line);
    if (!entry) return false;                 // 不在条目里 → 交给浏览器默认处理
    var isEntryItself = (line === entry);

    var nl = document.createElement('div');
    nl.className = 'ql-line';
    var moved = null;
    if (line.lastChild) {
        try {
            var after = document.createRange();
            after.setStart(range.endContainer, range.endOffset);
            after.setEndAfter(line.lastChild);
            moved = after.extractContents();
        } catch (e) {
            moved = null;
        }
    }
    var hasTail = !!(moved && (moved.textContent.replace(/[\s\u200B]/g, '').length > 0 || moved.querySelector('img')));
    var wantsFormat = (RE.wanted && (RE.wanted.size !== null || RE.wanted.color));
    if (hasTail) {
        nl.appendChild(moved);
    } else if (!wantsFormat) {
        // 没有格式要求：给一个 <br> 让光标有地方落（老行为）
        nl.appendChild(document.createElement('br'));
    }
    // 有格式要求时不预放 <br>：交给 placeAnchor 放锚点，否则 <br> + 锚点会多出一行空行

    if (isEntryItself) entry.appendChild(nl);
    else line.parentNode.insertBefore(nl, line.nextSibling);

    if (hasTail) {
        // 回车是从「已有内容中间」劈开的：光标停在劈开处，格式跟着原来那截走
        var r = document.createRange();
        r.setStart(nl, 0);
        r.collapse(true);
        sel.removeAllRanges();
        sel.addRange(r);
    } else {
        // 纯空行：放格式锚点，光标落到带格式的零宽字符之后 ——
        // 这样换行后打出来的字才是「按钮上显示的那一档 + 那个颜色」
        RE.placeAnchor(nl);
    }

    RE.refreshDividers();
    RE.callback();
    return true;
};

RE.editor.addEventListener('beforeinput', function(e) {
    if (e.inputType !== 'insertParagraph') return;
    try {
        if (RE.insertLineInEntry()) e.preventDefault();
    } catch (err) {
        // 出问题就退回浏览器默认行为，绝不吞掉用户的回车
    }
});

// ===== PATCH(QuickLog v2.4): 选中文字 → 浮出「问 AI」 =====
//
// 为什么不用系统选择工具栏（复制/全选那条）：那是 WebView 自己的 ActionMode，
// 往里塞自定义菜单项在各家系统上表现不一致，也没法保证一定能加进去。
// 这里自己做一个悬浮小按钮，显示/隐藏完全由 JS 掌握，最可控。
//
// 位置在视口底部居中（正文最下面那条工具栏的正上方）；点它不会把选区弄丢
// （pointerdown 里 preventDefault 保住选区），点完把选中的文字交给宿主。
RE.lastSelection = '';
RE.lastEntryStamp = '';
RE.aiPill = null;

/**
 * 选中位置所在的条目，取它开头的时间戳（如 "[Wed 2026-10-28 13:20:00]"）。
 * 有了它，宿主就能只带「当前这一条」整条记录的上下文，而不是只有半句话。
 */
RE.stampAtSelection = function() {
    try {
        var sel = window.getSelection();
        if (!sel || !sel.rangeCount) return '';
        var node = sel.getRangeAt(0).startContainer;
        if (node && node.nodeType !== 1) node = node.parentElement;
        while (node && node !== RE.editor) {
            if (node.classList && node.classList.contains('ql-entry')) {
                var m = String(node.textContent || '').match(/^\s*(\[[^\]]+\])/);
                return m ? m[1] : '';
            }
            node = node.parentElement;
        }
    } catch (e) { /* 忽略 */ }
    return '';
};

RE.ensureAiPill = function() {
    if (RE.aiPill) return RE.aiPill;
    var el = document.createElement('div');
    el.id = 'ql-ai-pill';
    el.textContent = '🤖 问 AI';
    el.addEventListener('pointerdown', function(e) {
        e.preventDefault();          // 保住选区：按下时不把光标放回正文
        e.stopPropagation();
    });
    el.addEventListener('click', function(e) {
        e.preventDefault();
        e.stopPropagation();
        var t = String(window.getSelection() || '');
        if (!t.replace(/\s/g, '')) return;
        RE.lastSelection = t;
        RE.lastEntryStamp = RE.stampAtSelection();
        RE.hideAiPill();
        // 交给宿主：RichEditor 拦截 re-ai:// → 打开 AI 助手（选中这段 + 当前整条记录）
        window.location.href = 're-ai://1';
    });
    // 必须挂到 <html> 上，不能挂 body：body 是 display:table + table-layout:fixed，
    // 往里塞一个非 table-cell 的子元素，浏览器会补一个匿名单元格 —— 正文那一格就被挤成一半宽
    // （实测 504px → 252px，整个排版跟着塌）。<html> 是普通块级盒子，固定定位的子元素不影响它。
    document.documentElement.appendChild(el);
    RE.aiPill = el;
    return el;
};

RE.hideAiPill = function() {
    if (RE.aiPill) RE.aiPill.style.display = 'none';
};

/** 根节点色（跟 App 主题色走）：按钮底色用 var(--ql-accent) */
RE.setAccent = function(hex) {
    try {
        document.body.style.setProperty('--ql-accent', hex);
    } catch (e) { /* 老内核不支持就退回 CSS 默认色 */ }
};

/** 主机的「问 AI」按钮用：取刚才选中的文字（选区已收起也能拿到） */
RE.selectedText = function() {
    var t = RE.lastSelection;
    if (!t) {
        var sel = window.getSelection();
        t = sel ? String(sel) : '';
    }
    RE.lastSelection = '';
    return String(t || '').slice(0, 8000);
};

RE.syncAiPill = function() {
    var sel = window.getSelection();
    var txt = sel ? String(sel.toString()) : '';
    var inEditor = !!(sel && sel.anchorNode && RE.editor.contains(sel.anchorNode));
    var show = inEditor && txt.replace(/\s/g, '').length > 0;
    if (!show) {
        RE.hideAiPill();
        return;
    }
    var el = RE.ensureAiPill();
    el.style.display = 'block';
};

// 选完字才判断，别在拖动手柄的过程中反复算
document.addEventListener('selectionchange', function() {
    if (RE._selTimer) clearTimeout(RE._selTimer);
    RE._selTimer = setTimeout(function() {
        RE._selTimer = null;
        try { RE.syncAiPill(); } catch (e) { /* 忽略 */ }
    }, 120);
});
// ===== end PATCH(QuickLog v2.4) =====
// ===== end PATCH(QuickLog) =====