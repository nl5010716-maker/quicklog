package com.sea.quicklog

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 字号 / 字色记忆的**纯逻辑**部分（v2.8）。
 *
 * 真机上的「回车不丢」没法用单测覆盖（那是 execCommand 内核行为），
 * 这里只钉住三件容易出错的事：
 *  1. 脏数据不能让编辑器崩（越界档位落回「中」）
 *  2. 色值格式统一大写 `#RRGGBB`（JS 侧 `RE.toHex` 也返回大写，两边要能对上）
 *  3. 三档像素映射与 style.css 一致（14 / 18 / 30）
 */
class EditorFormatTest {

    @Test
    fun 三档像素与样式表一致() {
        assertEquals(2, EditorFormat.sizeOf(0))
        assertEquals(4, EditorFormat.sizeOf(1))
        assertEquals(6, EditorFormat.sizeOf(2))
        assertEquals(14, EditorFormat.pxOf(0))
        assertEquals(18, EditorFormat.pxOf(1))
        assertEquals(30, EditorFormat.pxOf(2))
    }

    @Test
    fun 越界档位落回中档() {
        assertEquals(EditorFormat.DEFAULT_STEP, EditorFormat.normalizeStep(-1))
        assertEquals(EditorFormat.DEFAULT_STEP, EditorFormat.normalizeStep(3))
        assertEquals(EditorFormat.DEFAULT_STEP, EditorFormat.normalizeStep(99))
    }

    @Test
    fun 档位文字与档位对应() {
        assertEquals("小", EditorFormat.labelOf(0))
        assertEquals("中", EditorFormat.labelOf(1))
        assertEquals("大", EditorFormat.labelOf(2))
        // 越界也返回「中」，按钮上不会出现空字
        assertEquals("中", EditorFormat.labelOf(7))
    }

    @Test
    fun 色值统一大写且校验格式() {
        assertEquals("#FF3B30", EditorFormat.normalizeColor("#ff3b30"))
        assertEquals("#1A1A1A", EditorFormat.normalizeColor("  #1a1a1a  "))
    }

    @Test
    fun 非法色值回默认黑() {
        assertEquals(EditorFormat.DEFAULT_COLOR, EditorFormat.normalizeColor(null))
        assertEquals(EditorFormat.DEFAULT_COLOR, EditorFormat.normalizeColor(""))
        assertEquals(EditorFormat.DEFAULT_COLOR, EditorFormat.normalizeColor("red"))
        assertEquals(EditorFormat.DEFAULT_COLOR, EditorFormat.normalizeColor("rgba(0,0,0,.5)"))
        assertEquals(EditorFormat.DEFAULT_COLOR, EditorFormat.normalizeColor("#FFF"))
    }

    @Test
    fun 色板八色都是合法色值() {
        // 色板里任何一格写错，点下去都会被 normalizeColor 打回黑色 —— 用这条兜住
        for (c in EditorFormat.COLORS) {
            assertEquals(c.uppercase(), EditorFormat.normalizeColor(c))
        }
        assertEquals(8, EditorFormat.COLORS.size)
    }
}
