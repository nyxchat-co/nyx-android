package com.nyx.nyxchat.data.directory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [DirectoryTransport] that stands in for the onion service: `GET <base><path>` on [client], with
 * no redirect followed, as every [com.nyx.nyxchat.data.tor.TorHttp] client has it. [paths] records
 * what was asked for.
 */
class LocalDirectoryTransport(
    private val base: String,
    private val client: OkHttpClient = OkHttpClient(),
) : DirectoryTransport {

    val paths = CopyOnWriteArrayList<String>()

    override suspend fun <T> get(path: String, headers: Map<String, String>, read: (Response) -> T): T = withContext(Dispatchers.IO) {
        paths += path
        val request = Request.Builder().url(base + path).get().apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        client.newBuilder().followRedirects(false).followSslRedirects(false).build().newCall(request).execute().use(read)
    }
}
