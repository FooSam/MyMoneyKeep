package com.example.util

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 全專案共用之單例 OkHttpClient 連線池，避免各模組重複建立連線池與 TLS 握手。
 */
object NetworkClient {
    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun withTimeouts(connectSec: Long, readSec: Long): OkHttpClient {
        return sharedClient.newBuilder()
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .readTimeout(readSec, TimeUnit.SECONDS)
            .build()
    }
}
