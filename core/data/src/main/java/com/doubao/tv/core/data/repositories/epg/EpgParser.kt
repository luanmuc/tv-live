package com.doubao.tv.core.data.repositories.epg

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import com.doubao.tv.core.data.entities.epg.Epg
import com.doubao.tv.core.data.entities.epg.EpgList
import com.doubao.tv.core.data.entities.epg.EpgProgramme
import com.doubao.tv.core.data.entities.epg.EpgProgrammeList
import com.doubao.tv.core.data.utils.ChannelAlias
import com.doubao.tv.core.data.utils.Loggable
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.time.measureTimedValue

object EpgParser : Loggable("EpgParser") {
    // ThreadLocal.withInitial 在 Android 21-25 不可用，用 initialValue 兼容老电视。
    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    }

    private fun parseTime(time: String?): Long {
        val value = time?.trim().orEmpty()
        if (value.length < 14) return 0
        return runCatching { timeFormat.get()!!.parse(value)?.time ?: 0 }.getOrDefault(0)
    }

    private data class ChannelItem(
        val id: String,
        val displayNames: MutableList<String> = mutableListOf(),
        var icon: String? = null,
    )

    private data class ProgrammeItem(
        val channel: String,
        val start: Long,
        val end: Long,
        val title: String,
    )

    /**
     * 从当前 <programme> 开始标签一直跳到它的 END_TAG。
     * 返回时 parser 位于 </programme>，外层再 next() 即可。
     */
    private fun skipProgramme(parser: XmlPullParser, depth: Int) {
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (parser.depth == depth) return
                else -> Unit
            }
        }
    }

    private fun parseProgramme(
        parser: XmlPullParser,
        channelIds: Set<String>,
    ): ProgrammeItem? {
        val depth = parser.depth
        val channel = parser.getAttributeValue(null, "channel")
        if (channel.isNullOrBlank() || channel !in channelIds) {
            skipProgramme(parser, depth)
            return null
        }

        val start = parseTime(parser.getAttributeValue(null, "start"))
        val end = parseTime(parser.getAttributeValue(null, "stop"))
        var title = ""

        // title 不一定紧跟在 programme 后面（有的源先给 desc / category），
        // 必须一直找到 title 或 programme 结束，不能假设 nextTag() 就是 title。
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return ProgrammeItem(channel, start, end, title)
                XmlPullParser.START_TAG -> {
                    if (parser.name == "title") {
                        title = runCatching { parser.nextText() }.getOrDefault("")
                        // nextText 后已在 </title>；继续跳到 </programme>。
                        skipProgramme(parser, depth)
                        return ProgrammeItem(channel, start, end, title)
                    }
                }

                XmlPullParser.END_TAG -> if (parser.depth == depth) {
                    return ProgrammeItem(channel, start, end, title)
                }

                else -> Unit
            }
        }
    }

    private suspend fun parse(inputStream: InputStream) = withContext(Dispatchers.IO) {
        inputStream.use { stream ->
            val parser: XmlPullParser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(stream.reader(Charsets.UTF_8))

            val totalBytes = inputStream.available().toLong()
            var bytesRead: Long
            var lastLoggedProgress = 0

            var lastChannel: ChannelItem? = null
            val channelList = mutableListOf<ChannelItem>()
            val channelIds = mutableSetOf<String>()
            val programmeList = mutableListOf<ProgrammeItem>()

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                bytesRead = totalBytes - stream.available().toLong()
                if (totalBytes > 0) {
                    val progress = (bytesRead.toDouble() / totalBytes * 100).toInt()
                    if (progress / 10 > lastLoggedProgress / 10) {
                        lastLoggedProgress = progress
                        log.v("节目单xml解析进度：$progress%")
                    }
                }

                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "channel" -> {
                                lastChannel = ChannelItem(parser.getAttributeValue(null, "id").orEmpty())
                            }

                            "display-name" -> {
                                lastChannel?.let {
                                    val displayName =
                                        ChannelAlias.standardChannelName(parser.nextText())
                                    if (displayName.isNotBlank()) {
                                        it.displayNames.add(displayName)
                                    }
                                }
                            }

                            "icon" -> {
                                lastChannel?.let {
                                    it.icon = parser.getAttributeValue(null, "src")
                                }
                            }

                            "programme" -> {
                                runCatching { parseProgramme(parser, channelIds) }
                                    .getOrNull()
                                    ?.let { programmeList.add(it) }
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "channel" -> {
                                lastChannel?.let {
                                    if (it.displayNames.isNotEmpty() && it.id.isNotBlank()) {
                                        channelList.add(it)
                                        channelIds.add(it.id)
                                    }
                                }
                                lastChannel = null
                            }
                        }
                    }
                }
                eventType = parser.next()
            }

            val programmesByChannel = programmeList.groupBy { it.channel }
            EpgList(channelList.map { channel ->
                Epg(
                    channelList = channel.displayNames,
                    logo = channel.icon,
                    programmeList = EpgProgrammeList(
                        programmesByChannel[channel.id]?.map { programme ->
                            EpgProgramme(programme.start, programme.end, programme.title)
                        } ?: emptyList()
                    )
                )
            })
        }
    }

    suspend fun fromXml(inputStream: InputStream): EpgList {
        return runCatching {
            log.d("开始解析节目单xml...")
            val t = measureTimedValue { parse(inputStream) }
            log.i("节目单xml解析完成", null, t.duration)

            t.value
        }
            .onFailure { log.e("节目单xml解析失败", it) }
            .getOrThrow()
    }
}
