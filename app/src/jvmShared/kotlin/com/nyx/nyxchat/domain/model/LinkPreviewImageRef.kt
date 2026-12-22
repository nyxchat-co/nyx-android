package com.nyx.nyxchat.domain.model

/**
 * The Coil model of a link preview's thumbnail: the message it belongs to, nothing else. The data
 * layer's fetcher looks the picture up when a request runs and hands it to the isolated decoder,
 * so a model the UI holds opens nothing by itself. It has to stay this small: the memory cache key
 * is the message id alone.
 */
data class LinkPreviewImageRef(val messageId: String)
