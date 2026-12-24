package gemel

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val IMAGE_REQUEST_TIMEOUT_SECONDS = 30L
private const val MAX_TCP_PORT = 65_535

private data class RemoteImageSource(val uri: URI, val host: String)

internal fun downloadAttachmentImage(url: String): ByteArray {
    val source = parseImageSource(url)
    val address = resolveImageAddress(source.host)
    val client = imageHttpClient(source.host, address)
    return try {
        val request = Request.Builder().url(source.uri.toASCIIString()).header("Accept", "image/*").build()
        client.newCall(request).execute().use(::readImageResponse)
    } catch (e: IOException) {
        throw RequestFailed("image download failed", e)
    } finally {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}

private fun parseImageSource(url: String): RemoteImageSource {
    val uri =
        try {
            URI(url)
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("invalid image URL", e)
        }
    val host =
        uri.host?.removeSurrounding("[", "]")
            ?: throw IllegalArgumentException("image URL must be absolute HTTP(S)")
    require(
        uri.scheme in setOf("http", "https") &&
            uri.userInfo == null &&
            (uri.port == -1 || uri.port in 1..MAX_TCP_PORT)
    ) {
        "image URL must be an absolute HTTP(S) URL without credentials"
    }
    return RemoteImageSource(uri, host)
}

private fun resolveImageAddress(host: String): InetAddress {
    val addresses =
        try {
            InetAddress.getAllByName(host).toList()
        } catch (e: java.net.UnknownHostException) {
            throw IllegalArgumentException("image URL host could not be resolved", e)
        }
    require(addresses.isNotEmpty() && addresses.all(::isPublicImageAddress)) {
        "image URL resolves to a non-public address"
    }
    return addresses.first()
}

private fun imageHttpClient(host: String, address: InetAddress): OkHttpClient =
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (!hostname.equals(host, true))
                        throw java.net.UnknownHostException("unexpected host")
                    return listOf(address)
                }
            }
        )
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(IMAGE_REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

private fun readImageResponse(reply: Response): ByteArray {
    require(reply.code == HttpURLConnection.HTTP_OK) { "image download returned HTTP ${reply.code}" }
    val mime = reply.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    require(AttachmentImageFormats.supports(mime)) { "unsupported remote image MIME type: $mime" }
    val content = reply.body ?: throw RequestFailed("image download returned an empty response")
    require(content.contentLength() <= MAX_IMAGE_BYTES) { "image exceeds 20 MiB limit" }
    return content.byteStream().takeBytes(MAX_IMAGE_BYTES + 1).also {
        require(it.size <= MAX_IMAGE_BYTES) { "image exceeds 20 MiB limit" }
    }
}
