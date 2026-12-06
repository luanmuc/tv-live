package com.doubao.tv.core.data.repositories.epg.fetcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * 在 OkHttp 的请求回调内把响应读完，再返回可脱离 Response 生命周期的内存流。
 *
 * 不能直接把 ResponseBody.byteStream() 返回给上层：String.request 的 finally 会
 * response.close()，底层流随之关闭，后续缓存/解析必然抛 “closed”。
 * 同时按魔数判断 gzip，兼容 .gz 文件、Content-Encoding: gzip 以及伪装成 xml 的压缩流。
 */
internal object EpgBodyReader {

    suspend fun readXml(body: ResponseBody): InputStream = withContext(Dispatchers.IO) {
        val raw = body.bytes()
        if (raw.isEmpty()) throw IllegalStateException("节目单响应为空")

        val xml = if (raw.size >= 2 &&
            raw[0] == 0x1f.toByte() &&
            raw[1] == 0x8b.toByte()
        ) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
        } else {
            raw
        }

        if (xml.isEmpty()) throw IllegalStateException("节目单解压后为空")
        ByteArrayInputStream(xml)
    }
}
