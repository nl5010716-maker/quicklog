package com.sea.quicklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Scroller
import kotlin.math.abs

/**
 * 主页三页容器（v2.9）：成长 / 日志 / 知了，全屏横向滑动翻页。
 *
 * ## 为什么自己写，不用 ViewPager2
 * `ViewPager2` 默认会销毁离得远的页 —— 第①页是 WebView，一旦销毁重建，
 * 正文会弹回顶部、光标和滚动位置全丢（v2.7 第一版就死在这上面）。
 * 这个容器**三页常驻**，翻页只是 `scrollTo`，任何一页都不会被 detach。
 *
 * ## 全屏左右滑
 * 手机正文的光标位置由系统「点输入栏 → 长按移动光标」负责，不需要 App 占着中间划屏。
 * 因此这里不再限制起手位置：任意位置横向拖动都翻页，纵向滚动仍交给页面自己。
 *
 * ## 悬浮键
 * 右下角 3 个悬浮键（＋/🏷/☑）仍由宿主通过 [touchBlock] 标出，点按不被翻页抢走。
 */
class PagerHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    /** 翻到某页（动画结束后也会回调一次，宿主据此切底栏/圆点） */
    var onPageChanged: ((Int) -> Unit)? = null

    /** 宿主需要临时保留页面手势时可关掉翻页 */
    var swipeEnabled: Boolean = true

    /** 返回 true = 这个按下点属于宿主自己的控件（右侧悬浮键），不算手势 */
    var touchBlock: ((x: Float, y: Float) -> Boolean)? = null

    var currentPage: Int = 0
        private set

    val pageCount: Int get() = childCount

    private val density = resources.displayMetrics.density

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val minVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()

    private val scroller = Scroller(context)
    private var velocity: VelocityTracker? = null

    private var active = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var downPage = 0
    private var downBlocked = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        }
        // 旋转 / 键盘弹出导致重排时，保持在当前页（否则会停在两页中间）
        if (!scroller.isFinished) scroller.abortAnimation()
        scrollTo(currentPage * w, 0)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!swipeEnabled || childCount <= 1) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                downPage = currentPage
                downBlocked = touchBlock?.invoke(downX, downY) == true
                active = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!active) return false
                // block 只在 DOWN 时算一次，避免每个 MOVE 都调用 getLocationOnScreen
                // 全屏横向拖动都翻页；纵向滚动仍交给 WebView / 页面自己
                if (!PagerGesturePolicy.shouldIntercept(
                        downX, downY, ev.x, ev.y, touchSlop, downBlocked
                    )
                ) return false
                // 接管：当前事件之后都进 onTouchEvent（lastX 已在 DOWN 里备好）
                if (!scroller.isFinished) scroller.abortAnimation()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> active = false
        }
        return false
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!swipeEnabled) return false
        if (velocity == null) velocity = VelocityTracker.obtain()
        velocity?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                downPage = currentPage
                active = true
                if (!scroller.isFinished) scroller.abortAnimation()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!active) return false
                val dx = lastX - event.x
                lastX = event.x
                val max = (childCount - 1) * width
                scrollTo((scrollX + dx).toInt().coerceIn(0, max), 0)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!active) return false
                active = false
                velocity?.computeCurrentVelocity(1000)
                settle()
                velocity?.recycle()
                velocity = null
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** 松手：按「甩动速度 → 位移 → 半页」三级判断落到哪一页 */
    private fun settle() {
        val w = width
        if (w <= 0 || childCount <= 1) return
        val moved = scrollX - downPage * w
        val v = velocity?.xVelocity ?: 0f
        var target = downPage
        when {
            v > minVelocity && moved < -touchSlop -> target = downPage - 1
            v < -minVelocity && moved > touchSlop -> target = downPage + 1
            moved > w / 4f -> target = downPage - 1
            moved < -w / 4f -> target = downPage + 1
        }
        setCurrentPage(target, true)
    }

    fun setCurrentPage(page: Int, animate: Boolean = true) {
        if (childCount == 0) return
        val target = page.coerceIn(0, childCount - 1)
        val w = width
        currentPage = target
        if (animate && w > 0 && !scroller.isFinished) {
            scroller.startScroll(scrollX, 0, target * w - scrollX, 0, 260)
            postInvalidateOnAnimation()
        } else if (animate && w > 0) {
            scroller.startScroll(scrollX, 0, target * w - scrollX, 0, 260)
            postInvalidateOnAnimation()
        } else {
            scroller.abortAnimation()
            scrollTo(target * w, 0)
        }
        onPageChanged?.invoke(target)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        velocity?.recycle()
        velocity = null
        scroller.abortAnimation()
        super.onDetachedFromWindow()
    }
}

/**
 * 翻页圆点（v2.8）：底栏正上方居中，当前页实心放大的主题色。
 *
 * 为什么单独画：用 3 个 View 切换背景要写一堆状态；
 * 自绘只要一个 `selected` 字段，点一下还能直接跳页。
 */
class PageDots @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onDotClick: ((Int) -> Unit)? = null

    var count: Int = 3
        set(value) {
            field = value.coerceAtLeast(1)
            invalidate()
        }

    var selected: Int = 0
        set(value) {
            field = value.coerceIn(0, (count - 1).coerceAtLeast(0))
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val radius = 3.5f * density
    private val gap = 18f * density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var accent: Int = Color.parseColor("#3B82F6")
    var inactive: Int = Color.parseColor("#D0D4DA")

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            (18 * density).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        val total = (count - 1) * gap
        var x = width / 2f - total / 2f
        val y = height / 2f
        for (i in 0 until count) {
            paint.color = if (i == selected) accent else inactive
            canvas.drawCircle(x, y, if (i == selected) radius * 1.25f else radius, paint)
            x += gap
        }
    }

    fun applyAccent(color: Int) {
        accent = color
        invalidate()
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val total = (count - 1) * gap
            var x = width / 2f - total / 2f
            for (i in 0 until count) {
                if (abs(event.x - x) <= gap / 2f) {
                    onDotClick?.invoke(i)
                    break
                }
                x += gap
            }
            performClick()
        }
        return true
    }
}
