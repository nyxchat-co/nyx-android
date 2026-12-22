package com.nyx.nyxchat.data.attachments.view

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import com.nyx.nyxchat.data.directory.OrgLogoFetcher
import com.nyx.nyxchat.data.directory.OrgLogoKeyer
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.LinkPreviewImageRef
import com.nyx.nyxchat.domain.model.OrgLogoRef
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the app's Coil ImageLoader needs to show attachment images (`docs/protocols/attachments.md`, "On the device",
 * the attachments protocol), added by [attachmentImages]:
 * - [OrgLogoFetcher], which fetches an organisation's logo over the pinned client with no redirect,
 *   a size cap and a JPEG or PNG check;
 * - [AttachmentRequestInterceptor], which turns the disk cache off for every [AttachmentImageRef]
 *   request, whatever the request asked for, so no attachment image is ever written to Coil's disk
 *   cache, and keeps no bitmap of a request that outlived the app lock in the memory cache;
 * - a memory cache key made of the part and the item's local id;
 * - [NyxAttachmentFetcher], which decrypts the item or reads its thumbnail, and
 *   [LinkPreviewThumbFetcher], which reads a link preview's thumbnail by its message id, and
 *   [AvatarFetcher], which reads a profile picture by its chat and revision;
 * - [IsolatedImageDecoderDecoder], which decodes them in the isolated process, and
 *   [AnimatedImageDecoder], which plays an animated item;
 * - [AttachmentMemoryCache] as the loader's memory cache, which the app lock empties.
 *
 * The Application builds the loader on the first image the app loads, which can be before any
 * PIN. Building these builds no DAO, no file store and no decoder service: the fetcher's store and
 * the decoder reach them through `dagger.Lazy` when a request runs (`PrePinInjectionGraphTest`).
 */
@Singleton
class AttachmentImageComponents @Inject constructor(
    private val fetcher: NyxAttachmentFetcher,
    private val linkPreviewFetcher: LinkPreviewThumbFetcher,
    private val avatarFetcher: AvatarFetcher,
    private val decoder: IsolatedImageDecoderDecoder,
    private val animatedDecoder: AnimatedImageDecoder,
    private val memoryCache: AttachmentMemoryCache,
    private val session: Lazy<SessionUsableCheck>,
    private val orgLogoFetcher: OrgLogoFetcher,
) {
    /** Adds the attachment interceptor, keyer, fetcher and decoder to [registry], ahead of Coil's own. */
    fun addTo(registry: ComponentRegistry.Builder) {
        registry.add(AttachmentRequestInterceptor(memoryCache) { session.get().checkSessionUsable() })
        registry.add(AttachmentImageKeyer, AttachmentImageRef::class)
        registry.add(fetcher, AttachmentImageRef::class)
        registry.add(LinkPreviewImageKeyer, LinkPreviewImageRef::class)
        registry.add(linkPreviewFetcher, LinkPreviewImageRef::class)
        registry.add(AvatarKeyer, AvatarRef::class)
        registry.add(avatarFetcher, AvatarRef::class)
        registry.add(OrgLogoKeyer, OrgLogoRef::class)
        registry.add(orgLogoFetcher, OrgLogoRef::class)
        registry.add(decoder)
        registry.add(animatedDecoder)
    }

    /** The loader's memory cache. */
    fun memoryCache(): MemoryCache = memoryCache.cache()
}

/**
 * Gives this loader the attachment components and their memory cache. [components] is resolved
 * when the loader is built, not before.
 */
fun ImageLoader.Builder.attachmentImages(components: Lazy<AttachmentImageComponents>): ImageLoader.Builder = memoryCache { components.get().memoryCache() }
    .components { components.get().addTo(this) }

/**
 * Runs every attachment and link preview thumbnail request with Coil's disk cache off, and keeps none of its bitmaps in
 * the memory cache past the app lock. Other requests pass unchanged.
 *
 * Coil puts a decoded bitmap in the memory cache before the request returns here. A request that
 * was still running when [memoryCache] was emptied, or that ends once the session is not usable,
 * takes its bitmap out of the cache again and fails with
 * [AttachmentViewException.Reason.SESSION_CLOSED].
 */
internal class AttachmentRequestInterceptor(
    private val memoryCache: AttachmentMemoryCache,
    private val sessionUsable: () -> Boolean,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (request.data !is AttachmentImageRef && request.data !is LinkPreviewImageRef && request.data !is AvatarRef) return chain.proceed()
        val generation = memoryCache.generation()
        val result = (if (request.diskCachePolicy == CachePolicy.DISABLED) chain else chain.withRequest(request.newBuilder().diskCachePolicy(CachePolicy.DISABLED).build())).proceed()
        if (result !is SuccessResult || (memoryCache.generation() == generation && sessionUsable())) return result
        result.memoryCacheKey?.let(memoryCache::remove)
        throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
    }
}

/** The memory cache key of an attachment image: its part and the item's local id. */
internal object AttachmentImageKeyer : Keyer<AttachmentImageRef> {
    override fun key(data: AttachmentImageRef, options: Options): String = "nyx-attachment:${data.part.name}:${data.attachmentId}"
}
