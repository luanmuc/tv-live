package com.doubao.tv.core.data.repositories.epg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import com.doubao.tv.core.data.entities.epg.EpgList
import com.doubao.tv.core.data.entities.epgsource.EpgSource
import com.doubao.tv.core.data.network.EpgHttpClient
import com.doubao.tv.core.data.network.HttpException
import com.doubao.tv.core.data.network.requestWithClient
import com.doubao.tv.core.data.repositories.FileCacheRepository
import com.doubao.tv.core.data.repositories.epg.fetcher.EpgFetcher
import com.doubao.tv.core.data.utils.Globals
import com.doubao.tv.core.data.utils.Logger
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.time.measureTimedValue

/**
 * 节目单获取
 */
class EpgRepository(private val source: EpgSource) :
    FileCacheRepository(source.cacheFileName("json")) {

    private val log = Logger.create("EpgRepository")
    private val epgXmlRepository = EpgXmlRepository(source)

    private fun isExpired(lastModified: Long): Boolean {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return dateFormat.format(System.currentTimeMillis()) != dateFormat.format(lastModified)
    }

    private suspend fun refresh(allowCachedXmlOnFailure: Boolean): String {
        val xml = epgXmlRepository.getXml(allowCachedXmlOnFailure)
        val epgList = EpgParser.fromXml(xml)
        if (epgList.isEmpty()) throw Exception("获取节目单为空")

        return Globals.json.encodeToString(epgList)
    }

    /**
     * 获取节目单列表。
     *
     * @param forceRefresh 忽略当天的 JSON 缓存，重新联网并解析；用于“节目单源检测”。
     * @param allowCachedXmlOnFailure 联网失败时是否退回上一次成功下载的 XML。
     */
    suspend fun getEpgList(
        forceRefresh: Boolean = false,
        allowCachedXmlOnFailure: Boolean = true,
    ): EpgList = withContext(Dispatchers.Default) {
        try {
            val xmlJson = if (forceRefresh) {
                getOrRefresh({ _, _ -> true }) { refresh(allowCachedXmlOnFailure) }
            } else {
                getOrRefresh({ lastModified, _ -> isExpired(lastModified) }) {
                    refresh(allowCachedXmlOnFailure)
                }
            }

            return@withContext Globals.json.decodeFromString<EpgList>(xmlJson).also { epgList ->
                log.i("加载节目单（${source.name}）：${epgList.size}个频道，${epgList.sumOf { it.programmeList.size }}个节目")
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            log.e("加载节目单（${source.name}）失败", ex)
            throw ex
        }
    }

    override suspend fun clearCache() {
        epgXmlRepository.clearCache()
        super.clearCache()
    }

    /**
     * 读取本 source 上一次成功解析的节目单缓存（不判断日期）。
     *
     * 当天源站全挂时用它兜底，避免打开软件就直接报“获取失败”。
     */
    suspend fun getCachedEpgList(): EpgList? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(Globals.cacheDir, source.cacheFileName("json"))
            if (!file.exists()) return@runCatching null
            Globals.json.decodeFromString<EpgList>(file.readText())
        }.onFailure {
            log.w("读取节目单缓存失败（${source.name}）", it)
        }.getOrNull()
    }

    companion object {
        suspend fun clearAllCache() = withContext(Dispatchers.IO) {
            EpgSource.cacheDir.deleteRecursively()
        }
    }
}

/**
 * 节目单xml获取
 */
private class EpgXmlRepository(private val source: EpgSource) :
    FileCacheRepository(source.cacheFileName("xml")) {

    private val log = Logger.create("EpgXmlRepository")

    suspend fun getXml(allowCachedFallback: Boolean = true): InputStream {
        return try {
            getOrRefreshInputStream(0) {
                log.i("开始获取节目单（${source.name}）xml: ${source.url}")

                try {
                    val t = measureTimedValue {
                        source.url.requestWithClient(EpgHttpClient.client) { response, request ->
                            val fetcher =
                                EpgFetcher.instances.first { it.isSupport(request.url.toString()) }
                            // 必须在 request 回调内读完 body：回调结束后 response 会被 close。
                            fetcher.fetch(response.body!!)
                        }
                    }
                    log.i("获取节目单（${source.name}）xml成功", null, t.duration)

                    t.value
                } catch (ex: Exception) {
                    log.e("获取节目单（${source.name}）xml失败", ex)
                    throw HttpException("获取节目单xml失败，请检查网络连接", ex)
                }
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            if (!allowCachedFallback) throw ex

            val cached = getCachedInputStreamOrNull()
                ?: throw ex
            log.w("获取节目单（${source.name}）xml失败，使用上次缓存", ex)
            cached
        }
    }
}
