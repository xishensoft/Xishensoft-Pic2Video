package com.xishensoft.duocut.model

/**
 * 时间轴上的一切时间都用整数微秒，见 docs/duocut/工程格式v4.md §2。
 * 不用 Double 秒，避免导入、切分、叠加时把误差累积到帧以下。
 */
@JvmInline
value class Us(val value: Long) : Comparable<Us> {
    init {
        require(value >= 0L) { "时间不能是负数：$value" }
    }

    override fun compareTo(other: Us): Int = value.compareTo(other.value)

    operator fun plus(other: Us): Us = Us(value + other.value)

    companion object {
        val ZERO: Us = Us(0L)

        fun ofMillis(millis: Long): Us = Us(millis * 1000L)
    }
}
