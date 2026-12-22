package com.nyx.nyxchat.domain.model

/**
 * The Coil model of an organisation's logo: the absolute URL the verified directory entry
 * published. The data layer's fetcher is the only thing that opens it, and only on the mediator
 * origin, so a model the UI holds fetches nothing by itself.
 */
data class OrgLogoRef(val url: String) {
    override fun toString(): String = "OrgLogoRef"
}
