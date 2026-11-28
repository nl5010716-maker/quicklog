package com.sea.quicklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * 字号三档「胶囊」（v2.8）：小 ｜ 中 ｜ 大 并排，点哪档就是哪档。
 *
 * 为什么不用 3 个 Button 拼：三档要看起来是**一个整体**（选中段用主题色实底，
 * 其余透明），用 Button 拼会有 3 套背景/内边距，视觉上会散、点起来还各自留缝。
 * 这里自绘，一个 View 管三格，宽度固定 = 3 × 高度，不会把底栏挤变形。
 *
 * 为什么是固定 View 而不是动态 addView：v2.7 的教训 ——
 * WebView 容器的兄弟 View 数量一变就会重新布局，正文被顶回顶部。
 * 所以这个 View 写死在 activity_main.xml 里，永远只改选中态。
 *
 * 长按：只有回调（宿主用来提示「字号键固定」），不弹换功能菜单。
 */
class FontSizeSegmented @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onStepSelected: ((Int) -> Unit)? = null
    var onLongPress: (() -> Unit)? = null

    /** 当前档位（0/1/2），越界落回「中」 */
    var step: Int = EditorFormat.DEFAULT_STEP
        private set

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * resources.displayMetrics.scaledDensity
        isFakeBoldText = false
    }

    private val rect = RectF()

    // 配色：跟主题走（applyPalette 写进来），默认给一套安全的浅色
    private var accent = Color.parseColor("#3B82F6")
    private var onAccent = Color.WHITE
    private var textSub = Color.parseColor("#9AA0A6")
    private var border = Color.parseColor("#DFE1E6")
    private var radius = dp(10f)

    private val longPressRunnable = Runnable { onLongPress?.invoke() }
    private var downIndex = -1

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "字号：小 中 大"
    }

    fun applyPalette(pal: UiTheme.Palette) {
        accent = pal.accent
        onAccent = pal.onAccent
        textSub = pal.textSub
        border = pal.border
        radius = UiTheme.corner(context, pal, 10f)
        invalidate()
    }

    /** 宿主同步档位（从 prefs 读回来时用），不触发回调 */
    fun setStepSilently(step: Int) {
        this.step = EditorFormat.normalizeStep(step)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 高度 40dp、宽度 = 3 段 × 40dp —— 在 5 格底栏里约等于 1.6 格宽
        val h = dp(40f).toInt()
        setMeasuredDimension(dp(120f).toInt(), h)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = dp(1f)

        // 外框
        rect.set(inset, inset, w - inset, h - inset)
        bgPaint.style = Paint.Style.FILL
        bgPaint.color = Color.WHITE
        canvas.drawRoundRect(rect, radius, radius, bgPaint)
        bgPaint.style = Paint.Style.STROKE
        bgPaint.strokeWidth = inset
        bgPaint.color = border
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // 选中段：主题色实底
        val segW = w / 3f
        rect.set(step * segW + inset, inset, (step + 1) * segW - inset, h - inset)
        selPaint.color = accent
        canvas.drawRoundRect(rect, radius, radius, selPaint)

        // 三个字
        val baseline = h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        for (i in 0..2) {
            textPaint.color = if (i == step) onAccent else textSub
            canvas.drawText(EditorFormat.LABELS[i], segW * i + segW / 2f, baseline, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downIndex = indexAt(event.x)
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, 500)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // 手指移出原本那一格就取消长按，避免「想滑走却弹提示」
                if (indexAt(event.x) != downIndex) removeCallbacks(longPressRunnable)
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                val i = indexAt(event.x)
                if (i >= 0 && i == downIndex && i != step) {
                    step = i
                    invalidate()
                    onStepSelected?.invoke(i)
                }
                downIndex = -1
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                downIndex = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun indexAt(x: Float): Int {
        if (width <= 0) return -1
        val i = (x / (width / 3f)).toInt()
        return i.coerceIn(0, 2)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }
}
