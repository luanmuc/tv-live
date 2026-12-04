package com.doubao.tv.core.data.playback

/**
 * 直播播放的唯一时间/缓冲口径。
 *
 * 起播、卡顿判定、换线冷却、换台过渡都从这里取值，避免各层各写一套数字后互相打架。
 */
object PlaybackTuning {
    /** 起播只等 2.5 秒，先出画面；后续继续向前填满缓冲。 */
    const val START_BUFFER_MS = 2_500L

    /** 播放稳定后的目标缓冲下限。 */
    const val MIN_BUFFER_MS = 20_000L

    /** 最大前向缓冲。 */
    const val MAX_BUFFER_MS = 60_000L

    /** 播放中真正断流后，重新起播需要攒的缓冲；比起播更保守。 */
    const val REBUFFER_MS = 6_000L

    /** 连续缓冲超过这个时长才认为“卡顿”，起播缓冲不触发。 */
    const val STALL_DETECT_MS = 10_000L

    /** 卡顿后每隔多久重新评估一次，不重复切同一条线。 */
    const val STALL_RECHECK_MS = 10_000L

    /** 两次卡顿换线之间的最小间隔。 */
    const val STALL_COOLDOWN_MS = 30_000L

    /** 一次播放会话内最多因卡顿换几次线。 */
    const val MAX_STALL_SWITCHES = 2

    /** 错误换线的最小间隔；错误比卡顿更急，允许快速兜底。 */
    const val ERROR_COOLDOWN_MS = 1_000L

    /** 换台后延迟多久开始深度预检当前频道备用线。 */
    const val CHANNEL_PROBE_DELAY_MS = 500L

    /** 深度预检结果的复用时间；失败线路 10 分钟后允许重试。 */
    const val DEEP_CHECK_FRESH_MS = 10 * 60 * 1000L

    /** 出画面后频道信息过渡层再停留多久，避免换台显得拖沓。 */
    const val TEMP_SCREEN_HIDE_MS = 800L
}
