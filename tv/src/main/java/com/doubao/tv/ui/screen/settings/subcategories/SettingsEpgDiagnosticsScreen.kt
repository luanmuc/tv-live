package com.doubao.tv.ui.screen.settings.subcategories

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.tooling.preview.Preview
import androidx.tv.material3.Text
import com.doubao.tv.core.data.entities.epgsource.EpgSource
import com.doubao.tv.core.data.repositories.epg.EpgDiagnostics
import com.doubao.tv.core.data.repositories.epg.EpgProbeResult
import com.doubao.tv.core.data.utils.Constants
import com.doubao.tv.ui.screen.settings.components.SettingsCategoryScreen
import com.doubao.tv.ui.screen.settings.components.SettingsListItem
import com.doubao.tv.ui.theme.MyTvTheme

/**
 * 节目单源检测：真实联网拉取并解析每个内置/自定义源，显示频道数、节目数、
 * 与当前频道列表的匹配数、核心频道覆盖和耗时。
 *
 * 这里故意 forceRefresh=true 且不允许 XML 缓存兜底，避免把“缓存能读”
 * 误报成“网络源可用”；如果网络失败但本机有缓存，会单独标成“缓存可用”。
 */
@Composable
fun SettingsEpgDiagnosticsScreen(
    modifier: Modifier = Modifier,
    sourcesProvider: () -> List<EpgSource> = { Constants.EPG_SOURCE_LIST },
    expectedChannelNamesProvider: () -> Set<String> = { emptySet() },
    onBackPressed: () -> Unit = {},
) {
    val sources = remember { sourcesProvider() }
    val expectedChannelNames = remember { expectedChannelNamesProvider() }

    var testing by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<EpgProbeResult>>(emptyList()) }

    LaunchedEffect(Unit) {
        testing = true
        results = EpgDiagnostics.probe(
            sources = sources,
            expectedChannelNames = expectedChannelNames,
            timeoutMs = Constants.EPG_SOURCE_TIMEOUT_MS,
            concurrency = 4,
            forceRefresh = true,
            allowCachedXmlOnFailure = false,
            cacheFallback = true,
        ).sortedByDescending { it.score }
        testing = false
    }

    SettingsCategoryScreen(
        modifier = modifier,
        header = { Text("设置 / 节目单 / 源检测") },
        onBackPressed = onBackPressed,
    ) { firstItemFocusRequester ->
        item {
            SettingsListItem(
                modifier = Modifier.focusRequester(firstItemFocusRequester),
                headlineContent = if (testing) "正在检测节目单源..." else "检测完成",
                supportingContent = if (testing) {
                    "并发测试 ${sources.size} 个源，最多约 15 秒；不会改动当前已选源"
                } else {
                    "共 ${results.size} 个源，匹配频道数按当前 ${expectedChannelNames.size} 个频道名统计"
                },
                trailingContent = if (testing) "请稍候" else "",
            )
        }

        items(results) { result ->
            SettingsListItem(
                headlineContent = result.source.name,
                supportingContent = result.describe(expectedChannelNames.size),
                trailingContent = when {
                    result.hasData && result.matchedChannels > 0 && !result.fromCache -> "可用"
                    result.hasData && result.fromCache -> "仅缓存"
                    result.hasData -> "无匹配"
                    else -> "失败"
                },
            )
        }

        item {
            SettingsListItem(
                headlineContent = "说明",
                supportingContent = "“可用”= 本次真实联网成功且能匹配当前频道；“仅缓存”= 网络失败但本机有上次解析结果。检测结果只用于判断源质量，不会自动切换当前源。",
            )
        }
    }
}

private fun EpgProbeResult.describe(expectedCount: Int): String {
    if (!hasData) {
        val reason = when {
            timedOut -> "超时"
            error != null -> error?.message?.take(80) ?: error?.javaClass?.simpleName ?: "未知错误"
            else -> "无数据"
        }
        return "失败：$reason · 耗时 ${durationMs}ms"
    }

    return buildString {
        if (fromCache) append("仅缓存 · ")
        append("匹配 $matchedChannels")
        if (expectedCount > 0) append("/$expectedCount")
        append(" 个频道")
        append(" · $channelCount 个频道 / $programmeCount 个节目")
        append(" · 核心 $keyMatchedChannels/${EpgDiagnostics.KEY_CHANNELS.size}")
        append(" · ${durationMs}ms")
    }
}

@Preview(device = "id:Android TV (720p)")
@Composable
private fun SettingsEpgDiagnosticsScreenPreview() {
    MyTvTheme {
        SettingsEpgDiagnosticsScreen()
    }
}
