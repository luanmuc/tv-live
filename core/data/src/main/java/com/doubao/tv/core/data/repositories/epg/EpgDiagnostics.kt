package com.doubao.tv.core.data.repositories.epg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import com.doubao.tv.core.data.entities.epg.Epg
import com.doubao.tv.core.data.entities.epg.EpgList
import com.doubao.tv.core.data.entities.epgsource.EpgSource

/**
 * 单个节目单源的探测结果。
 *
 * 不参与序列化，只用于启动时择优和设置页“节目单源检测”。
 */
data class EpgProbeResult(
    val source: EpgSource,
    val epgList: EpgList? = null,
    val channelCount: Int = 0,
    val programmeCount: Int = 0,
    val matchedChannels: Int = 0,
    val keyMatchedChannels: Int = 0,
    val durationMs: Long = 0,
    val error: Throwable? = null,
    val timedOut: Boolean = false,
    val fromCache: Boolean = false,
) {
    val hasData: Boolean get() = epgList != null && epgList.isNotEmpty()

    /**
     * 匹配频道数优先；核心频道覆盖用于避免“多两个冷门频道、却少了 CCTV1”的源胜出。
     * 一个核心频道按 5 个普通频道计权，51zmt（28/28 核心）会优先于
     * 112114（27/28 核心、只多 2 个普通频道）。
     */
    val score: Int
        get() = matchedChannels * 1000 +
            keyMatchedChannels * 5_000 +
            minOf(programmeCount / 100, 99) -
            if (fromCache) 1 else 0
}

object EpgDiagnostics {
    /**
     * 央视 + 主要卫视。数量不多，但足以判断一个源是不是“能日常用”的节目单。
     */
    val KEY_CHANNELS = setOf(
        "CCTV1", "CCTV2", "CCTV3", "CCTV4", "CCTV5", "CCTV5+", "CCTV6", "CCTV7",
        "CCTV8", "CCTV9", "CCTV10", "CCTV11", "CCTV12", "CCTV13", "CCTV14",
        "CCTV15", "CCTV16", "CCTV17",
        "湖南卫视", "东方卫视", "浙江卫视", "江苏卫视", "北京卫视",
        "广东卫视", "深圳卫视", "安徽卫视", "山东卫视", "湖北卫视",
    )

    /**
     * 并发探测多个源，单个源超时后不影响其他源。
     *
     * @param forceRefresh true 时忽略当天 JSON 缓存，真正走网络，用于“节目单源检测”。
     * @param cacheFallback 网络失败后是否退回该源上一次成功缓存；启动兜底时使用。
     */
    suspend fun probe(
        sources: List<EpgSource>,
        expectedChannelNames: Set<String>,
        timeoutMs: Long,
        concurrency: Int = 3,
        forceRefresh: Boolean = false,
        allowCachedXmlOnFailure: Boolean = true,
        cacheFallback: Boolean = false,
    ): List<EpgProbeResult> = coroutineScope {
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        sources.distinctBy { it.url }.map { source ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val startedAt = System.currentTimeMillis()
                    var list: EpgList? = null
                    var error: Throwable? = null
                    var timedOut = false

                    try {
                        list = withTimeoutOrNull(timeoutMs) {
                            EpgRepository(source).getEpgList(
                                forceRefresh = forceRefresh,
                                allowCachedXmlOnFailure = allowCachedXmlOnFailure,
                            )
                        }
                        if (list == null) timedOut = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e
                    }

                    var fromCache = false
                    if (list == null && cacheFallback) {
                        list = try {
                            EpgRepository(source).getCachedEpgList()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        fromCache = list != null
                    }

                    buildResult(
                        source = source,
                        list = list,
                        expectedChannelNames = expectedChannelNames,
                        durationMs = System.currentTimeMillis() - startedAt,
                        error = error,
                        timedOut = timedOut,
                        fromCache = fromCache,
                    )
                }
            }
        }.awaitAll()
    }

    /** 只读本机缓存，不联网。 */
    suspend fun probeCache(
        sources: List<EpgSource>,
        expectedChannelNames: Set<String>,
    ): List<EpgProbeResult> = coroutineScope {
        sources.distinctBy { it.url }.map { source ->
            async(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                val list = try {
                    EpgRepository(source).getCachedEpgList()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }

                buildResult(
                    source = source,
                    list = list,
                    expectedChannelNames = expectedChannelNames,
                    durationMs = System.currentTimeMillis() - startedAt,
                    error = null,
                    timedOut = false,
                    fromCache = list != null,
                )
            }
        }.awaitAll()
    }

    private fun buildResult(
        source: EpgSource,
        list: EpgList?,
        expectedChannelNames: Set<String>,
        durationMs: Long,
        error: Throwable?,
        timedOut: Boolean,
        fromCache: Boolean,
    ): EpgProbeResult {
        if (list == null) {
            return EpgProbeResult(
                source = source,
                durationMs = durationMs,
                error = error,
                timedOut = timedOut,
                fromCache = fromCache,
            )
        }

        val names = list.asSequence()
            .flatMap { it.channelList.asSequence() }
            .toSet()
        val matched = if (expectedChannelNames.isEmpty()) names.size
        else names.count { it in expectedChannelNames }
        val keyMatched = names.count { it in KEY_CHANNELS && (expectedChannelNames.isEmpty() || it in expectedChannelNames) }

        return EpgProbeResult(
            source = source,
            epgList = list,
            channelCount = list.size,
            programmeCount = list.sumOf { it.programmeList.size },
            matchedChannels = matched,
            keyMatchedChannels = keyMatched,
            durationMs = durationMs,
            error = error,
            timedOut = timedOut,
            fromCache = fromCache,
        )
    }

    /**
     * 合并多个源：前一个源已经占用的频道名不再被后一个源覆盖，
     * 这样最佳源提供节目单，其他源只补空缺频道。
     */
    fun merge(best: EpgList, others: List<EpgList>): EpgList {
        if (others.isEmpty()) return best

        val seen = mutableSetOf<String>()
        val merged = mutableListOf<Epg>()
        for (list in listOf(best) + others) {
            for (epg in list) {
                val newNames = epg.channelList.filter { it !in seen }
                if (newNames.isEmpty()) continue

                seen.addAll(newNames)
                merged.add(epg)
            }
        }
        return EpgList(merged)
    }
}
