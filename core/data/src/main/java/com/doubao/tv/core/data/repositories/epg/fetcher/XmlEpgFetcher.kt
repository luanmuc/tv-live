package com.doubao.tv.core.data.repositories.epg.fetcher

import okhttp3.ResponseBody
import java.io.InputStream

/**
 * 节目单xml数据获取
 */
class XmlEpgFetcher : EpgFetcher {
    override fun isSupport(url: String): Boolean {
        return url.endsWith(".xml")
    }

    override suspend fun fetch(body: ResponseBody): InputStream = EpgBodyReader.readXml(body)
}
