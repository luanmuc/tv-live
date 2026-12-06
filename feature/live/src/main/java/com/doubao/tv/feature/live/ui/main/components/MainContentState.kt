package com.doubao.tv.feature.live.ui.main.components

import com.doubao.tv.settings.VideoPlayerDisplayMode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.doubao.tv.core.data.entities.channel.Channel
import com.doubao.tv.core.data.entities.channel.ChannelGroupList
import com.doubao.tv.core.data.entities.channel.ChannelGroupList.Companion.channelFirstOrNull
import com.doubao.tv.core.data.entities.channel.ChannelGroupList.Companion.channelGroupIdx
import com.doubao.tv.core.data.entities.channel.ChannelGroupList.Companion.channelIdx
import com.doubao.tv.core.data.entities.channel.ChannelGroupList.Companion.channelLastOrNull
import com.doubao.tv.core.data.entities.channel.ChannelGroupList.Companion.channelList
import com.doubao.tv.core.data.entities.channel.ChannelLine
import com.doubao.tv.core.data.entities.channel.ChannelLineList
import com.doubao.tv.core.data.entities.channel.ChannelList
import com.doubao.tv.core.data.entities.epg.EpgProgramme
import com.doubao.tv.core.data.entities.epg.EpgProgrammeReserve
import com.doubao.tv.core.data.entities.epg.EpgProgrammeReserveList
import com.doubao.tv.core.data.playback.PlaybackTuning
import com.doubao.tv.core.data.utils.ChannelUtil
import com.doubao.tv.core.data.utils.LineHealth
import com.doubao.tv.core.data.utils.Loggable
import com.doubao.tv.feature.live.playback.PlaybackCoordinator
import com.doubao.tv.core.util.utils.urlHost
import com.doubao.tv.ui.material.Snackbar
import com.doubao.tv.ui.screen.settings.SettingsViewModel
import com.doubao.tv.ui.screen.settings.settingsVM
import com.doubao.tv.feature.live.ui.videoplayer.VideoPlayerState
import com.doubao.tv.feature.live.ui.videoplayer.player.VideoPlayer
import com.doubao.tv.feature.live.ui.videoplayer.rememberVideoPlayerState
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

@Stable
class MainContentState(
    private val coroutineScope: CoroutineScope,
    private val videoPlayerState: VideoPlayerState,
    private val channelGroupListProvider: () -> ChannelGroupList = { ChannelGroupList() },
    private val favoriteChannelListProvider: () -> ChannelList = { ChannelList() },
    private val settingsViewModel: SettingsViewModel,
) : Loggable("MainContentState") {
    private var _currentChannel by mutableStateOf(Channel())
    val currentChannel get() = _currentChannel

    private var _currentChannelLineIdx by mutableIntStateOf(0)
    val currentChannelLineIdx get() = _currentChannelLineIdx

    val currentChannelLine get() = _currentChannel.lineList[_currentChannelLineIdx]

    private val playbackCoordinator = PlaybackCoordinator()

    private var _currentPlaybackEpgProgramme by mutableStateOf<EpgProgramme?>(null)
    val currentPlaybackEpgProgramme get() = _currentPlaybackEpgProgramme

    private var _tempChannelScreenHideJob: Job? = null
    private var _stablePlaybackResetJob: Job? = null
    private var _warmupJob: Job? = null

    private var _isTempChannelScreenVisible by mutableStateOf(false)
    var isTempChannelScreenVisible
        get() = _isTempChannelScreenVisible
        set(value) {
            _isTempChannelScreenVisible = value
        }

    private var _isChannelScreenVisible by mutableStateOf(false)
    var isChannelScreenVisible
        get() = _isChannelScreenVisible
        set(value) {
            _isChannelScreenVisible = value
        }

    private var _isVideoPlayerControllerScreenVisible by mutableStateOf(false)
    var isVideoPlayerControllerScreenVisible
        get() = _isVideoPlayerControllerScreenVisible
        set(value) {
            _isVideoPlayerControllerScreenVisible = value
        }

    private var _isQuickOpScreenVisible by mutableStateOf(false)
    var isQuickOpScreenVisible
        get() = _isQuickOpScreenVisible
        set(value) {
            _isQuickOpScreenVisible = value
        }

    private var _isEpgScreenVisible by mutableStateOf(false)
    var isEpgScreenVisible
        get() = _isEpgScreenVisible
        set(value) {
            _isEpgScreenVisible = value
        }

    private var _isChannelLineScreenVisible by mutableStateOf(false)
    var isChannelLineScreenVisible
        get() = _isChannelLineScreenVisible
        set(value) {
            _isChannelLineScreenVisible = value
        }

    private var _isVideoPlayerDisplayModeScreenVisible by mutableStateOf(false)
    var isVideoPlayerDisplayModeScreenVisible
        get() = _isVideoPlayerDisplayModeScreenVisible
        set(value) {
            _isVideoPlayerDisplayModeScreenVisible = value
        }

    private var _isVideoTracksScreenVisible by mutableStateOf(false)
    var isVideoTracksScreenVisible
        get() = _isVideoTracksScreenVisible
        set(value) {
            _isVideoTracksScreenVisible = value
        }

    private var _isAudioTracksScreenVisible by mutableStateOf(false)
    var isAudioTracksScreenVisible
        get() = _isAudioTracksScreenVisible
        set(value) {
            _isAudioTracksScreenVisible = value
        }

    private var _isSubtitleTracksScreenVisible by mutableStateOf(false)
    var isSubtitleTracksScreenVisible
        get() = _isSubtitleTracksScreenVisible
        set(value) {
            _isSubtitleTracksScreenVisible = value
        }

    init {
        val channelGroupList = channelGroupListProvider()

        changeCurrentChannel(settingsViewModel.iptvChannelLastPlay.isEmptyOrElse {
            channelGroupList.channelFirstOrNull() ?: Channel.EMPTY
        })

        // 播放期间只预探测当前频道 + 收藏频道，避免启动就扫描整包 764 条线路。
        LineHealth.start(probeChannels(), _currentChannel, currentChannelLine.url)

        videoPlayerState.onReady {
            LineHealth.mark(currentChannelLine.url, true)
            settingsViewModel.iptvChannelLinePlayableUrlList += currentChannelLine.url
            settingsViewModel.iptvChannelLinePlayableHostList += currentChannelLine.url.urlHost()
            scheduleStablePlaybackReset()
            scheduleWarmUp()
        }

        videoPlayerState.onError {
            if (_currentPlaybackEpgProgramme != null) return@onError

            cancelStablePlaybackReset()
            LineHealth.mark(currentChannelLine.url, false)
            settingsViewModel.iptvChannelLinePlayableUrlList -= currentChannelLine.url
            settingsViewModel.iptvChannelLinePlayableHostList -= currentChannelLine.url.urlHost()
        }

        videoPlayerState.onInterrupt {
            changeCurrentChannel(
                _currentChannel,
                _currentChannelLineIdx,
                _currentPlaybackEpgProgramme
            )
        }

        videoPlayerState.onIsBuffering { isBuffering ->
            if (isBuffering) {
                _isTempChannelScreenVisible = true
            } else {
                _tempChannelScreenHideJob?.cancel()
                _tempChannelScreenHideJob = coroutineScope.launch {
                    val name = _currentChannel.name
                    val lineIdx = _currentChannelLineIdx
                    delay(PlaybackTuning.TEMP_SCREEN_HIDE_MS)
                    if (name == _currentChannel.name && lineIdx == _currentChannelLineIdx) {
                        _isTempChannelScreenVisible = false
                    }
                }
            }
        }
    }

    private fun getPrevFavoriteChannel(): Channel? {
        if (!settingsViewModel.iptvChannelFavoriteListVisible) return null

        val channelGroupList = channelGroupListProvider()
        val favoriteChannelList = favoriteChannelListProvider()

        if (_currentChannel !in favoriteChannelList) return null

        val currentIdx = favoriteChannelList.indexOf(_currentChannel)

        return favoriteChannelList.getOrElse(currentIdx - 1) {
            if (settingsViewModel.iptvChannelChangeListLoop) favoriteChannelList.lastOrNull()
            else channelGroupList.channelLastOrNull()
        }
    }

    private fun getNextFavoriteChannel(): Channel? {
        if (!settingsViewModel.iptvChannelFavoriteListVisible) return null

        val channelGroupList = channelGroupListProvider()
        val favoriteChannelList = favoriteChannelListProvider()

        if (_currentChannel !in favoriteChannelList) return null

        val currentIdx = favoriteChannelList.indexOf(_currentChannel)

        return favoriteChannelList.getOrElse(currentIdx + 1) {
            if (settingsViewModel.iptvChannelChangeListLoop) favoriteChannelList.firstOrNull()
            else channelGroupList.channelFirstOrNull()
        }
    }

    private fun getPrevChannel(): Channel {
        return getPrevFavoriteChannel() ?: run {
            val channelGroupList = channelGroupListProvider()
            return if (settingsViewModel.iptvChannelChangeListLoop) {
                val group =
                    channelGroupList.getOrElse(channelGroupList.channelGroupIdx(_currentChannel)) { channelGroupList.first() }
                val currentIdx = group.channelList.indexOf(_currentChannel)
                group.channelList.getOrElse(currentIdx - 1) { group.channelList.last() }
            } else {
                val currentIdx = channelGroupList.channelIdx(_currentChannel)
                channelGroupList.channelList.getOrElse(currentIdx - 1) {
                    channelGroupList.channelLastOrNull() ?: Channel()
                }
            }
        }
    }

    private fun getNextChannel(): Channel {
        return getNextFavoriteChannel() ?: run {
            val channelGroupList = channelGroupListProvider()
            return if (settingsViewModel.iptvChannelChangeListLoop) {
                val group =
                    channelGroupList.getOrElse(channelGroupList.channelGroupIdx(_currentChannel)) { channelGroupList.first() }
                val currentIdx = group.channelList.indexOf(_currentChannel)
                group.channelList.getOrElse(currentIdx + 1) { group.channelList.first() }
            } else {
                val currentIdx = channelGroupList.channelIdx(_currentChannel)
                channelGroupList.channelList.getOrElse(currentIdx + 1) {
                    channelGroupList.channelFirstOrNull() ?: Channel()
                }
            }
        }
    }

    private fun getLineIdx(lineList: ChannelLineList, lineIdx: Int? = null): Int {
        val idx = if (lineIdx == null) {
            val idx = lineList.indexOfFirst { line ->
                settingsViewModel.iptvChannelLinePlayableUrlList.contains(line.url)
            }

            if (idx < 0) {
                lineList.indexOfFirst { line ->
                    settingsViewModel.iptvChannelLinePlayableHostList.contains(line.url.urlHost())
                }
            } else idx
        } else (lineIdx + lineList.size) % lineList.size

        return max(0, min(idx, lineList.size - 1))
    }

    fun changeCurrentChannel(
        channel: Channel,
        lineIdx: Int? = null,
        playbackEpgProgramme: EpgProgramme? = null,
    ) {
        settingsViewModel.iptvChannelLastPlay = channel

        if (channel != _currentChannel) {
            playbackCoordinator.reset()
            _stablePlaybackResetJob?.cancel()
        }

        if (channel == _currentChannel && lineIdx == _currentChannelLineIdx && playbackEpgProgramme == _currentPlaybackEpgProgramme) return

        _warmupJob?.cancel()
        _warmupJob = null

        if (channel == _currentChannel && lineIdx != _currentChannelLineIdx) {
            settingsViewModel.iptvChannelLinePlayableUrlList -= currentChannelLine.url
            settingsViewModel.iptvChannelLinePlayableHostList -= currentChannelLine.url.urlHost()
        }

        _isTempChannelScreenVisible = true

        _currentChannel = channel
        _currentChannelLineIdx = getLineIdx(_currentChannel.lineList, lineIdx)

        _currentPlaybackEpgProgramme = playbackEpgProgramme

        // 换台后优先补测该频道的线路（延迟几秒，避开起播）
        LineHealth.probeChannel(_currentChannel, currentChannelLine.url)

        var url = currentChannelLine.playableUrl
        if (_currentPlaybackEpgProgramme != null) {
            val timeFormat = SimpleDateFormat("yyyyMMddHHmmss", Locale.getDefault())
            val query = listOf(
                "playseek=",
                timeFormat.format(_currentPlaybackEpgProgramme!!.startAt),
                "-",
                timeFormat.format(_currentPlaybackEpgProgramme!!.endAt),
            ).joinToString("")
            url = if (URI(url).query.isNullOrBlank()) "$url?$query" else "$url&$query"
            url = ChannelUtil.urlToCanPlayback(url)
        }
        val line = currentChannelLine.copy(url = url)

        log.d("播放${_currentChannel.name}（${_currentChannelLineIdx + 1}/${_currentChannel.lineList.size}）: $line")

        if (line.url.startsWith("webview://")) {
            videoPlayerState.metadata = VideoPlayer.Metadata()
            videoPlayerState.stop()
        } else {
            videoPlayerState.prepare(line)
        }
    }

    /**
     * 播放稳定 60 秒后才清空换线次数。
     *
     * 不能在 onReady 立即 reset：线路刚 ready 就报错/卡顿时会把次数清掉，
     * 导致在整组线路之间无限循环换线。
     */
    private fun scheduleStablePlaybackReset() {
        _stablePlaybackResetJob?.cancel()
        _stablePlaybackResetJob = coroutineScope.launch {
            delay(60_000)
            playbackCoordinator.reset()
        }
    }

    private fun cancelStablePlaybackReset() {
        _stablePlaybackResetJob?.cancel()
        _stablePlaybackResetJob = null
    }

    /**
     * 当前线路稳定后，挑一条已深度预检的备用线做静音预热。
     *
     * 深度预检是后台并发跑的，刚 ready 时不一定已经有结果，所以先等 2 秒，
     * 再每 2 秒重试，最多约 18 秒；一旦找到就用 Media3 的第二播放器持续跟到直播边缘。
     */
    private fun scheduleWarmUp() {
        _warmupJob?.cancel()
        if (_currentPlaybackEpgProgramme != null) return

        _warmupJob = coroutineScope.launch {
            // 先让当前线路稳定几秒，避免起播阶段和主播放器抢带宽。
            delay(2_000)
            repeat(8) {
                val line = chooseWarmUpLine()
                if (line != null) {
                    log.d("预热备用线路：${_currentChannel.name} ${line.name ?: line.url}")
                    videoPlayerState.warmUp(line)
                    return@launch
                }
                delay(2_000)
            }
        }
    }

    private fun chooseWarmUpLine(): ChannelLine? {
        if (_currentChannel.lineList.size <= 1) return null
        return _currentChannel.lineList
            .asSequence()
            .filter { it.url != currentChannelLine.url }
            .filter { it.playableUrl.startsWith("http") }
            .filter {
                it.manifestType == "hls" ||
                    it.playableUrl.contains(".m3u8", ignoreCase = true)
            }
            .filter { LineHealth.isReady(it.url) }
            .minByOrNull { LineHealth.latency(it.url) ?: Long.MAX_VALUE }
    }

    private fun lineScore(idx: Int): Long {
        val line = _currentChannel.lineList[idx]
        if (line.url == videoPlayerState.warmLineUrl() && LineHealth.isReady(line.url)) {
            return Long.MIN_VALUE
        }
        return LineHealth.latency(line.url) ?: Long.MAX_VALUE
    }

    /** 保留给外部显式重置（例如用户手动切台）。 */
    fun resetAutoSwitchLine() {
        _stablePlaybackResetJob?.cancel()
        playbackCoordinator.reset()
    }

    /**
     * 播放失败时自动切到下一条线路。
     *
     * 规则：同一频道内按顺序轮换线路，轮完一遍还没成功就停在错误提示，
     * 交给用户手动换源或换台，避免无限重试把设备拖死。
     */
    fun handlePlayerError() {
        val decision = playbackCoordinator.onError(
            lineCount = _currentChannel.lineList.size,
            currentLineIdx = _currentChannelLineIdx,
            isCatchup = _currentPlaybackEpgProgramme != null,
            // 报错优先切已验证线路；一条都没有时由策略兜底到顺序下一条。
            isLineAlive = { idx -> LineHealth.isReady(_currentChannel.lineList[idx].url) },
            lineScore = ::lineScore,
        )

        when (decision) {
            PlaybackCoordinator.Decision.Ignored -> return
            PlaybackCoordinator.Decision.Exhausted -> {
                log.d("线路全部不可用：${_currentChannel.name}")
                Snackbar.show("线路全部不可用，已停止自动换线；请检查网络或换源")
            }

            is PlaybackCoordinator.Decision.Switch -> {
                log.d("播放失败，自动换线到 ${_currentChannel.name} 第 ${decision.lineIndex + 1}/${decision.total} 条")
                Snackbar.show("线路不可用，自动切换到线路 ${decision.lineIndex + 1}/${decision.total}")
                changeCurrentChannel(_currentChannel, decision.lineIndex, _currentPlaybackEpgProgramme)
            }
        }
    }

    /**
     * 播放中连续缓冲时换到当前频道下一条更快的线路。
     *
     * 与报错共用会话换线计数，但卡顿更保守：只切已验证线路，一次会话最多 2 次，
     * 避免源站整体抖动时来回跳。
     */
    fun handlePlayerStall(): Boolean {
        if (_currentPlaybackEpgProgramme != null) return false

        val decision = playbackCoordinator.onStall(
            lineCount = _currentChannel.lineList.size,
            currentLineIdx = _currentChannelLineIdx,
            isCatchup = false,
            // 卡顿换线只切到“已深度预检、首个分片能拉”的备用线；
            // 还没预检完就宁可继续吃缓冲，避免切进另一条坏线。
            isLineAlive = { idx -> LineHealth.isReady(_currentChannel.lineList[idx].url) },
            lineScore = ::lineScore,
        )

        return when (decision) {
            PlaybackCoordinator.Decision.Ignored -> true
            PlaybackCoordinator.Decision.Exhausted -> {
                log.d("线路持续卡顿，暂停自动换线：${_currentChannel.name}")
                Snackbar.show("线路持续卡顿，已暂停自动换线；多频道同时这样通常是网络问题")
                false
            }

            is PlaybackCoordinator.Decision.Switch -> {
                cancelStablePlaybackReset()
                log.d("播放卡顿，自动换线到 ${_currentChannel.name} 第 ${decision.lineIndex + 1}/${decision.total} 条")
                Snackbar.show("线路卡顿，自动切换到线路 ${decision.lineIndex + 1}/${decision.total}")
                changeCurrentChannel(_currentChannel, decision.lineIndex, _currentPlaybackEpgProgramme)
                true
            }
        }
    }

    fun onChannelGroupListChanged(@Suppress("UNUSED_PARAMETER") channels: ChannelGroupList) {
        LineHealth.start(probeChannels(), _currentChannel, currentChannelLine.url)
    }

    private fun probeChannels(): List<Channel> =
        (listOf(_currentChannel) + favoriteChannelListProvider())
            .distinctBy { "${it.epgName}|${it.name}" }

    fun changeCurrentChannelToPrev() {
        changeCurrentChannel(getPrevChannel())
    }

    fun changeCurrentChannelToNext() {
        changeCurrentChannel(getNextChannel())
    }

    fun reverseEpgProgrammeOrNot(channel: Channel, programme: EpgProgramme) {
        val reverse = settingsViewModel.epgChannelReserveList.firstOrNull {
            it.test(channel, programme)
        }

        if (reverse != null) {
            settingsViewModel.epgChannelReserveList =
                EpgProgrammeReserveList(settingsViewModel.epgChannelReserveList - reverse)
            Snackbar.show("取消预约：${reverse.channel} - ${reverse.programme}")
        } else {
            val newReserve = EpgProgrammeReserve(
                channel = channel.name,
                programme = programme.title,
                startAt = programme.startAt,
                endAt = programme.endAt,
            )

            settingsViewModel.epgChannelReserveList =
                EpgProgrammeReserveList(settingsViewModel.epgChannelReserveList + newReserve)
            Snackbar.show("已预约：${channel.name} - ${programme.title}")
        }
    }

    fun supportPlayback(
        channel: Channel = _currentChannel,
        lineIdx: Int? = _currentChannelLineIdx,
    ): Boolean {
        val currentLineIdx = getLineIdx(channel.lineList, lineIdx)
        return ChannelUtil.urlSupportPlayback(channel.lineList[currentLineIdx].url)
    }
}

@Composable
fun rememberMainContentState(
    coroutineScope: CoroutineScope = rememberCoroutineScope(),
    videoPlayerState: VideoPlayerState = rememberVideoPlayerState(),
    channelGroupListProvider: () -> ChannelGroupList = { ChannelGroupList() },
    favoriteChannelListProvider: () -> ChannelList = { ChannelList() },
    settingsViewModel: SettingsViewModel = settingsVM,
): MainContentState {
    val favoriteChannelListProviderUpdated by rememberUpdatedState(favoriteChannelListProvider)

    return remember(settingsVM.videoPlayerCore) {
        MainContentState(
            coroutineScope = coroutineScope,
            videoPlayerState = videoPlayerState,
            channelGroupListProvider = channelGroupListProvider,
            favoriteChannelListProvider = favoriteChannelListProviderUpdated,
            settingsViewModel = settingsViewModel,
        )
    }
}
