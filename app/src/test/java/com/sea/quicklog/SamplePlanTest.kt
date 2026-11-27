package com.sea.quicklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采样计划的纯计算：时段解析、下一个检查点、应达笔数、增删时段。
 * 这些函数不碰 Android 对象，所以能直接跑 JVM 单测 —— 闹钟算错一天，是这类功能最烦的 bug。
 */
class SamplePlanTest {

    @Test
    fun parseSlots_默认两个时段且非法值被丢弃() {
        assertEquals(listOf(720, 1260), SamplePlan.parseSlots(null))
        assertEquals(listOf(720, 1260), SamplePlan.parseSlots(""))
        assertEquals(listOf(480, 720, 1260), SamplePlan.parseSlots("480, 720,1260"))
        // 越界、非数字、重复：一律清掉，别让脏数据把通知时间搞乱
        assertEquals(listOf(600), SamplePlan.parseSlots("abc,-5,600,600,2000"))
        // 全是脏数据就退回默认，不能返回空表（空表 = 永远不提醒）
        assertEquals(SamplePlan.DEFAULT_SLOTS, SamplePlan.parseSlots("oops,9999"))
    }

    @Test
    fun formatSlot_补零到HHmm() {
        assertEquals("00:01", SamplePlan.formatSlot(1))
        assertEquals("09:05", SamplePlan.formatSlot(545))
        assertEquals("22:30", SamplePlan.formatSlot(1350))
        assertEquals("12:00", SamplePlan.formatSlot(720))
    }

    @Test
    fun nextTriggerMinute_依次经过各时段_然后跨日() {
        val slots = listOf(720, 1260)
        assertEquals(720, SamplePlan.nextTriggerMinute(600, slots))
        assertEquals(720, SamplePlan.nextTriggerMinute(719, slots))
        assertEquals(1260, SamplePlan.nextTriggerMinute(720, slots))
        assertEquals(1350, SamplePlan.nextTriggerMinute(1260, slots))
        // 22:30 之后再没有今天的检查点 → 回到明天 00:01
        assertEquals(1, SamplePlan.nextTriggerMinute(1400, slots))
        assertEquals(1, SamplePlan.nextTriggerMinute(0, slots))
    }

    @Test
    fun requirementFor_第一个时段不催_收官要求全部() {
        val slots = listOf(720, 1260)
        assertEquals(0, SamplePlan.requirementFor(1, slots))
        assertEquals(0, SamplePlan.requirementFor(600, slots))
        assertEquals(0, SamplePlan.requirementFor(720, slots))
        assertEquals(1, SamplePlan.requirementFor(1260, slots))
        assertEquals(2, SamplePlan.requirementFor(1350, slots))
    }

    @Test
    fun missingLabel_指向缺的那一笔的时段起点() {
        val slots = listOf(720, 1260)
        assertEquals("12:00", SamplePlan.missingLabel(1, slots))
        assertEquals("21:00", SamplePlan.missingLabel(2, slots))
        // 越界不崩
        assertEquals("21:00", SamplePlan.missingLabel(9, slots))
    }

    @Test
    fun resizeSlots_变少保首尾_变多铺得开() {
        val two = listOf(720, 1260)
        val three = SamplePlan.resizeSlots(two, 3)
        assertEquals(3, three.size)
        assertTrue(three.contains(720) && three.contains(1260))
        // 变少：首尾留住，砍中间
        assertEquals(listOf(720, 1260), SamplePlan.resizeSlots(three, 2))
        // 变多到上限：数量对、无重复、都合法
        val six = SamplePlan.resizeSlots(two, 6)
        assertEquals(6, six.size)
        assertEquals(6, six.distinct().size)
        assertTrue(six.all { it in 0 until 24 * 60 })
        // 超过上限/下限会被夹住
        assertEquals(SamplePlan.MIN_COUNT, SamplePlan.resizeSlots(six, 1).size)
        assertEquals(SamplePlan.MAX_COUNT, SamplePlan.resizeSlots(six, 99).size)
    }

    @Test
    fun resizeSlots_加时段时不会挨得太近() {
        val slots = SamplePlan.resizeSlots(listOf(720, 1260), 4)
        val sorted = slots.sorted()
        for (i in 1 until sorted.size) {
            assertTrue("相邻时段间隔 ${sorted[i]} - ${sorted[i - 1]} 太近", sorted[i] - sorted[i - 1] >= 30)
        }
    }
}
