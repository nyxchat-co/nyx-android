package com.nyx.nyxchat

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private const val MERGED_MANIFEST_PROPERTY = "nyx.mergedManifest"
private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

/** The merged manifest of the variant under test, which the build hands to the unit test task (`app/build.gradle.kts`). */
internal fun parseMergedManifest(): Element {
    val path = System.getProperty(MERGED_MANIFEST_PROPERTY)
    assertNotNull(
        "$MERGED_MANIFEST_PROPERTY is not set; run this test through Gradle (:app:test<Variant>UnitTest), which passes the variant's merged manifest",
        path,
    )
    val file = File(path!!)
    assertTrue("merged manifest not found at $file", file.isFile)
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    return factory.newDocumentBuilder().parse(file).documentElement
}

internal fun Element.application(): Element = children("application").single()

internal fun Element.elements(tag: String): List<Element> {
    val nodes = getElementsByTagName(tag)
    return (0 until nodes.length).map { nodes.item(it) as Element }
}

internal fun Element.children(tag: String): List<Element> {
    val nodes = childNodes
    return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }
}

internal fun Element.androidAttribute(name: String): String = getAttributeNS(ANDROID_NS, name)

internal fun Element.androidName(): String = androidAttribute("name")
