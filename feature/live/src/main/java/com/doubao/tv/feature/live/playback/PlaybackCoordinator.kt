package com.doubao.tv.feature.live.playback

import com.doubao.tv.core.data.playback.PlaybackTuning

/**
 * 直播播放恢复策略。
 *
 * 起播缓冲、播放中卡顿、明确报错共用同一套“本次播放会话已经换了几次线”的计数：
 * - 报错更急：允许把同频道线路按顺序轮一遍，优先已验证线路，没人验证过也兜底；
 * - 卡顿更保守：只在备用线已深度预检通过时切，一次会话最多 2 次；
 * - 两者的冷却时间不同，但共用最后一次换线时间和会话计数，不再各维护一套状态。
 *
 * 不持有 Channel/Compose 状态，方便单测。
 */
class PlaybackCoordinator(
    private val errorCooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val stallCooldownMs: Long = DEFAULT_STALL_COOLDOWN_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var switchesInSession = 0
    private var lastSwitchAt = now() - maxOf(errorCooldownMs, stallCooldownMs)

    /** 切换频道或播放稳定后调用；只清空次数，不重置冷却时间。 */
    fun reset() {
        switchesInSession = 0
    }

    fun onError(
        lineCount: Int,
        currentLineIdx: Int,
        isCatchup: Boolean,
        lineScore: (Int) -> Long = { Long.MAX_VALUE },
        isLineAlive: (Int) -> Boolean,
    ): Decision = decide(
        reason = Reason.ERROR,
        lineCount = lineCount,
        currentLineIdx = currentLineIdx,
        isCatchup = isCatchup,
        lineScore = lineScore,
        isLineAlive = isLineAlive,
    )

    /**
     * 播放中连续缓冲时换线。
     *
     * 不兜底到未预检/失效线路；没有可切线路时继续等缓冲，由外层每 10 秒重试。
     */
    fun onStall(
        lineCount: Int,
        currentLineIdx: Int,
        isCatchup: Boolean,
        lineScore: (Int) -> Long = { Long.MAX_VALUE },
        isLineAlive: (Int) -> Boolean,
    ): Decision = decide(
        reason = Reason.STALL,
        lineCount = lineCount,
        currentLineIdx = currentLineIdx,
        isCatchup = isCatchup,
        lineScore = lineScore,
        isLineAlive = isLineAlive,
    )

    private fun decide(
        reason: Reason,
        lineCount: Int,
        currentLineIdx: Int,
        isCatchup: Boolean,
        lineScore: (Int) -> Long,
        isLineAlive: (Int) -> Boolean,
    ): Decision {
        if (isCatchup || lineCount <= 1) return Decision.Ignored

        val timestamp = now()
        val cooldown = if (reason == Reason.ERROR) errorCooldownMs else stallCooldownMs
        if (timestamp - lastSwitchAt < cooldown) return Decision.Ignored

        val maxSwitches = if (reason == Reason.ERROR) {
            lineCount - 1
        } else {
            minOf(MAX_STALL_ATTEMPTS, lineCount - 1)
        }
        if (switchesInSession >= maxSwitches) return Decision.Exhausted

        // 错误换线允许最后兜底到未验证线路；卡顿换线只切已验证线路。
        val nextIdx = chooseLine(
            lineCount = lineCount,
            currentLineIdx = currentLineIdx,
            isLineAlive = isLineAlive,
            lineScore = lineScore,
            allowFallback = reason == Reason.ERROR,
        ) ?: return Decision.Ignored

        lastSwitchAt = timestamp
        switchesInSession += 1
        return Decision.Switch(
            lineIndex = nextIdx,
            attempt = switchesInSession,
            total = lineCount,
        )
    }

    /** 从当前线路之后找一条活线；allowFallback=false 时没有活线就返回 null。 */
    private fun chooseLine(
        lineCount: Int,
        currentLineIdx: Int,
        isLineAlive: (Int) -> Boolean,
        lineScore: (Int) -> Long,
        allowFallback: Boolean,
    ): Int? {
        val safeIdx = ((currentLineIdx % lineCount) + lineCount) % lineCount
        val candidates = (1 until lineCount).map { (safeIdx + it) % lineCount }
        val alive = candidates.filter(isLineAlive)
        if (alive.isEmpty() && !allowFallback) return null
        val pool = alive.ifEmpty { candidates }
        return pool.minByOrNull { lineScore(it) } ?: safeIdx
    }

    private enum class Reason { ERROR, STALL }

    sealed interface Decision {
        data object Ignored : Decision
        data object Exhausted : Decision
        data class Switch(
            val lineIndex: Int,
            val attempt: Int,
            val total: Int,
        ) : Decision
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 1_000L
        const val DEFAULT_STALL_COOLDOWN_MS = PlaybackTuning.STALL_COOLDOWN_MS
        const val MAX_STALL_ATTEMPTS = PlaybackTuning.MAX_STALL_SWITCHES
    }
}
