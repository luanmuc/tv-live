package com.doubao.tv.core.data.repositories.epg.fetcher

import okhttp3.ResponseBody
import java.io.InputStream

/**
 * 缺省节目单数据获取：无扩展名或自定义地址也能按内容读取。
 */
class DefaultEpgFetcher : EpgFetcher {
    override fun isSupport(url: String): Boolean {
        return true
    }

    override suspend fun fetch(body: ResponseBody): InputStream = EpgBodyReader.readXml(body)
}
