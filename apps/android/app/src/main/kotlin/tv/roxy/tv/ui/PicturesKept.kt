@file:OptIn(coil3.annotation.ExperimentalCoilApi::class)

package tv.roxy.tv.ui

import coil3.network.CacheStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.request.Options

/**
 * What of the server's answers is kept on the phone as a picture: pictures. The loader keeps
 * any answer by itself, and a "no such picture" kept under a picture's address was read there
 * instead of asking, until the phone needed the room: a cover the server had made since stayed
 * a stand-in. One kept by an older build is not read either.
 */
internal object PicturesKept : CacheStrategy {
    private val NetworkResponse.isPicture get() = code in 200..299

    override suspend fun read(cacheResponse: NetworkResponse, networkRequest: NetworkRequest, options: Options): CacheStrategy.ReadResult =
        if (cacheResponse.isPicture) CacheStrategy.DEFAULT.read(cacheResponse, networkRequest, options) else CacheStrategy.ReadResult(networkRequest)

    override suspend fun write(cacheResponse: NetworkResponse?, networkRequest: NetworkRequest, networkResponse: NetworkResponse, options: Options): CacheStrategy.WriteResult =
        if (networkResponse.isPicture || networkResponse.code == 304) CacheStrategy.DEFAULT.write(cacheResponse, networkRequest, networkResponse, options) else CacheStrategy.WriteResult.DISABLED
}
