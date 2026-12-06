package com.doubao.tv.core.data.repositories.epg.fetcher

import okhttp3.ResponseBody
import java.io.InputStream

/**
 * 节目单xml.gz数据获取
 *
 * 具体解压由 [EpgBodyReader] 按 gzip 魔数判断，避免部分站点已经用
 * Content-Encoding: gzip 传输时被二次解压。
 */
class XmlGzEpgFetcher : EpgFetcher {
    override fun isSupport(url: String): Boolean {
        return url.endsWith(".gz")
    }

    override suspend fun fetch(body: ResponseBody): InputStream = EpgBodyReader.readXml(body)
}
