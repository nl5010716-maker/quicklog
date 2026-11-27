# tools —— 编辑器 JS 的无头测试台

`harness.html` 把 `app\src\main\assets\` 里真正的 `rich_editor.js` / `fill_composer.js` / CSS
加载进一个假页面，用 Edge 无头跑一遍编辑器行为，把结果写进页面 `<title>` 的 JSON 里。

**不需要真机、不需要模拟器**：命令行跑一次几秒出结果。

## 跑

```powershell
.\tools\run-harness.cmd
```

（`run-harness.cmd` 只是包一层，因为 PowerShell 默认执行策略会拦 `.ps1`；
真正干活的是 `run-harness.ps1`。）

## 看结果

输出的 JSON 里这几项是关键字段（值不符合预期就是回归）：

| 字段 | 期望 |
|---|---|
| `coveredFollowed` / `shift` / `caretVisibleAfter` | 键盘盖住光标时才动，最多一个键盘高度，动完光标可见 |
| `uncoveredFollowed` / `uncoveredShift` | 没被盖住时**完全不动**（`false` / `0`） |
| `widthBefore` / `widthAfterPill` / `widthAfterHide` | **三个数必须相等**（等于正文宽度）——按钮一出来版面就被挤窄，说明又把元素挂错容器了 |
| `pillShownOnSelection` / `pillHiddenAfterClear` | 选中浮出 `block`、清掉选区收起 `none` |
| `fillResult` / `fillNoBox` / `editorUntouched` | 填进别的网页输入框 `ok`、找不到输入框 `none`、不写脏正文 `true` |
| `callsAfter10Keys` | 连打 10 个字符只通知宿主 1 次（节流生效） |
| `linesAfterEnter` / `editorUntouched` | 回车留在条目内（`2` 行），不越界 |

## 注意

- Edge 的用户数据目录和 dump 输出都写到 `%TEMP%`，**不会在工程里留垃圾**。
- 改了 `rich_editor.js` / `fill_composer.js` 后必须跑一次；改了 Kotlin 侧不受影响。
- 新增场景：往 `harness.html` 里加一段，把断言写进 `out`，`run-harness.ps1` 会一并打印。
