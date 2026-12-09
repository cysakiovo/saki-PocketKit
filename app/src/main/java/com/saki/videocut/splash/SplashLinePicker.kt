package com.saki.videocut.splash

import kotlin.random.Random

/**
 * S2：开屏短句的时段划分。
 * 边界按计划：5~9 早、9~12 上午、12~14 中午、14~18 下午、18~23 晚、23~5 深夜。
 */
enum class DayPeriod {
    EARLY_MORNING,
    MORNING,
    NOON,
    AFTERNOON,
    EVENING,
    LATE_NIGHT,
}

/**
 * S2：开屏短句选句器。
 *
 * 纯逻辑，不依赖 Android / Compose，随机源由调用方传入，
 * 因此同一 seed 的结果可复现，也便于 JVM 单测。v1.8.0 只落逻辑，H4 才接到开屏页。
 */
object SplashLinePicker {

    /** 默认使用时段句的概率。 */
    const val DEFAULT_TIME_CHANCE = 0.3f

    /** 低概率彩蛋句的出现概率：约 25 次开屏出现一次。 */
    const val DEFAULT_RARE_CHANCE = 0.04f

    /**
     * 小时 → 时段。越界小时按 24 折回（24 → 0、-1 → 23），任何 int 都不会抛异常。
     */
    fun periodOf(hour: Int): DayPeriod {
        val h = ((hour % 24) + 24) % 24
        return when (h) {
            in 5..8 -> DayPeriod.EARLY_MORNING
            in 9..11 -> DayPeriod.MORNING
            in 12..13 -> DayPeriod.NOON
            in 14..17 -> DayPeriod.AFTERNOON
            in 18..22 -> DayPeriod.EVENING
            else -> DayPeriod.LATE_NIGHT
        }
    }

    /**
     * 从通用库 / 时段库里选一句。
     *
     * @param hour 当前小时，越界按 24 折回
     * @param general 通用短句池
     * @param byPeriod 分时段短句池，缺失的时段按空处理
     * @param lastLine 上次显示的句子，本次尽量不重复；null 表示没有历史
     * @param rnd 随机源，调用方持有；同一 seed 的调用序列结果稳定
     * @param timeChance 使用时段句的概率，超出 0~1 时自动夹取
     * @return 选中的句子；两个库都为空时返回空串，不抛异常
     */
    fun pick(
        hour: Int,
        general: List<String>,
        byPeriod: Map<DayPeriod, List<String>>,
        lastLine: String?,
        rnd: Random,
        timeChance: Float = DEFAULT_TIME_CHANCE,
        rare: List<String> = emptyList(),
        rareChance: Float = DEFAULT_RARE_CHANCE,
    ): String {
        // 低概率彩蛋句优先：先抽签，中就从 rare 里取，不中再走正常池子
        if (rare.isNotEmpty() && rnd.nextFloat() < rareChance.coerceIn(0f, 1f)) {
            return rare[rnd.nextInt(rare.size)]
        }
        val pool = resolvePool(hour, general, byPeriod, rnd, timeChance)
        if (pool.isEmpty()) {
            return ""
        }
        val lastIndex = if (lastLine == null) -1 else pool.indexOf(lastLine)
        return pool[pickIndex(pool.size, lastIndex, rnd)]
    }

    /**
     * 在 [size] 个候选里取一个下标，尽量避开 [lastIndex]。
     *
     * size <= 0 返回 0；size == 1 时只能返回 0（否则会死循环）；lastIndex 越界时不做避让。
     */
    fun pickIndex(size: Int, lastIndex: Int, rnd: Random): Int {
        if (size <= 0) {
            return 0
        }
        if (size <= 1) {
            return 0
        }
        val skipLast = lastIndex in 0 until size
        val count = if (skipLast) size - 1 else size
        val picked = rnd.nextInt(count)
        // 被挖掉的那个位置之后的候选整体后移一位
        return if (skipLast && picked >= lastIndex) picked + 1 else picked
    }

    /** 按概率决定用时段库还是通用库；通用库为空时退回时段库。抽签顺序固定，保证同 seed 稳定。 */
    private fun resolvePool(
        hour: Int,
        general: List<String>,
        byPeriod: Map<DayPeriod, List<String>>,
        rnd: Random,
        timeChance: Float,
    ): List<String> {
        val periodPool = byPeriod[periodOf(hour)].orEmpty()
        val preferTime = periodPool.isNotEmpty() && rnd.nextFloat() < timeChance.coerceIn(0f, 1f)
        return when {
            preferTime -> periodPool
            general.isNotEmpty() -> general
            else -> periodPool
        }
    }
}
