/**
 * PATCH(QuickLog v2.4): 把一段文字塞进「别的网页」的输入框（问 AI 用）。
 *
 * 为什么单独放一个资源文件：这段要在 DeepSeek 自己的页面里跑，不能依赖 editor 那边的
 * rich_editor.js；放成独立文件还能被 ql-test 的无头浏览器直接加载测试。
 *
 * 关键点：别看它在 DOM 里长得像 input，就以为「设置 value」就行 —— 网页是前端框架画的，
 * 值存在框架自己的状态里。必须走浏览器原生的输入通道，框架才会知道「用户输入了东西」：
 *   · textarea        → 用原型上的 value setter 写入，再补一个 input 事件
 *   · contenteditable → 聚焦后 execCommand('insertText')，等同真实打字
 *
 * 返回值：'ok' 填进去了 / 'none' 页面上找不到输入框（可能还没渲染完、或停在登录页）/ 'fail' 找到了但失败
 */
function qlFillComposer(text) {
  var t = String(text == null ? '' : text);
  if (!t) return 'none';

  function visible(el) {
    var r = el.getBoundingClientRect();
    if (!r || r.width <= 8 || r.height <= 8) return false;
    if (typeof window.innerHeight === 'number' && (r.bottom <= 0 || r.top >= window.innerHeight)) return false;
    var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
    if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
    return true;
  }

  /**
   * 能不能当成「输入框」用。
   * contenteditable 在聊天页里到处都是（历史消息气泡也是），要是挑错了往气泡里写字，
   * 等于偷偷改了对话记录。所以要求：显式标注是输入框（role=textbox），
   * 或者「内容几乎为空 + 高度不到半屏」（输入框就是这种矮矮的空盒子）。
   */
  function looksLikeComposer(el) {
    var role = (el.getAttribute('role') || '').toLowerCase();
    if (role === 'textbox') return true;
    var txt = (el.textContent || '').replace(/[\s\u200B]/g, '');
    if (txt.length > 40) return false;
    var r = el.getBoundingClientRect();
    if (typeof window.innerHeight === 'number' && r.height > window.innerHeight * 0.5) return false;
    return true;
  }

  var el = null, i;
  var tas = document.querySelectorAll('textarea');
  for (i = 0; i < tas.length; i++) {
    if (visible(tas[i])) { el = tas[i]; break; }
  }
  if (!el) {
    // contenteditable 从后往前找：输入框一般在页面最下面
    var ces = document.querySelectorAll('[contenteditable="true"]');
    for (i = ces.length - 1; i >= 0; i--) {
      if (visible(ces[i]) && looksLikeComposer(ces[i])) { el = ces[i]; break; }
    }
  }
  if (!el) return 'none';

  try { el.focus(); } catch (e) {}

  if (el.tagName === 'TEXTAREA') {
    try {
      var setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set;
      setter.call(el, t);
      el.dispatchEvent(new Event('input', { bubbles: true }));
      return el.value === t ? 'ok' : 'fail';
    } catch (e) {
      return 'fail';
    }
  }

  try {
    var sel = window.getSelection();
    var r = document.createRange();
    r.selectNodeContents(el);
    r.collapse(false);            // 光标放到末尾，别把已有内容顶掉
    sel.removeAllRanges();
    sel.addRange(r);
    return document.execCommand('insertText', false, t) ? 'ok' : 'fail';
  } catch (e) {
    return 'fail';
  }
}
