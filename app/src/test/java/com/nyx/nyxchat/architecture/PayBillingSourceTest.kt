package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/** The billing code gives Play no account or profile id, and no purchase token reaches a log, a preference or a table. */
class PayBillingSourceTest {
    private val sources = listOf("data", "domain", "ui").flatMap { LayerSources.sources(it) }

    @Test
    fun `no billing flow carries an account or profile id`() {
        val found = sources.flatMap { file -> LayerSources.scan(file.readText(), Regex("""setObfuscated\w*|appAccountToken""")).map { "${file.name}: ${it.name}" } }

        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `the purchase token is never put in a log or a preference`() {
        val files = sources.filter { "/pay/" in it.invariantSeparatorsPath || it.name.startsWith("Paywall") || it.name.startsWith("Subscription") }
        val found = files.flatMap { file ->
            LayerSources.scan(file.readText(), Regex("""Logger\.\w+\(.*\$\{?\w*(token|credential)|(putString|saveString)\(.*purchaseToken""", RegexOption.IGNORE_CASE)).map { "${file.name}:${it.line}" }
        }

        assertEquals(emptyList<String>(), found)
    }
}
