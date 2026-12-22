package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.control.ChatTimer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/**
 * Unit tests for [AttachmentDescriptorCodec] against every rule of `docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`".
 *
 * Runs under Robolectric for Android's `org.json`, which is the parser the inbound handlers hand
 * the body over in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AttachmentDescriptorCodecTest {

    private val codec = AttachmentDescriptorCodec()

    // the happy path

    @Test
    fun `should parse the example descriptor of attachments md`() {
        // Given
        val body = body(imageItem(), fileItem(), text = "The second page is the one I meant.")

        // When
        val descriptor = valid(body)

        // Then
        assertEquals("The second page is the one I meant.", descriptor.text)
        assertEquals(2, descriptor.items.size)

        val image = descriptor.items[0]
        assertEquals(AttachmentKind.IMAGE, image.kind)
        assertEquals("image/jpeg", image.mediaType)
        assertEquals(BLOB, image.blobId)
        assertArrayEquals(Base64.getUrlDecoder().decode(KEY), image.key)
        assertArrayEquals(Base64.getUrlDecoder().decode(DIGEST), image.digest)
        assertEquals(482_113L, image.size)
        assertEquals(483_328L, image.paddedSize)
        assertEquals(483_528L, image.ciphertextSize)
        assertEquals(1_920, image.width)
        assertEquals(1_440, image.height)
        assertArrayEquals(THUMB, image.thumbnail)
        assertNull(image.filename)

        val file = descriptor.items[1]
        assertEquals(AttachmentKind.FILE, file.kind)
        assertEquals("application/pdf", file.mediaType)
        assertEquals("Q3 report.pdf", file.filename)
        assertEquals(30_000L, file.size)
        assertEquals(30_720L, file.paddedSize)
        assertNull(file.width)
        assertNull(file.thumbnail)
    }

    @Test
    fun `should parse voice and video items`() {
        // When
        val descriptor = valid(body(voiceItem(), videoItem()))

        // Then
        val voice = descriptor.items[0]
        assertEquals(AttachmentKind.VOICE, voice.kind)
        assertEquals(7_400L, voice.durationMs)
        assertArrayEquals(ByteArray(64) { it.toByte() }, voice.waveform)
        assertNull(descriptor.text)

        val video = descriptor.items[1]
        assertEquals(AttachmentKind.VIDEO, video.kind)
        assertEquals(95_000L, video.durationMs)
        assertEquals(1_280, video.width)
        assertEquals(720, video.height)
    }

    @Test
    fun `should ignore unknown members at every level`() {
        // Given members a later version might add, of every JSON type
        val body = body(
            imageItem().apply {
                put("future", JSONObject().put("x", JSONArray().put(1.5).put(JSONObject.NULL)))
                put("blurhash", "LEHV6nWB2yk8pyo0adR*.7kCMdnj")
            },
        ).apply {
            put("reply_to", "828bf428-6dd5-4a16-9028-812b700303b2")
            put("ratio", 0.75)
            put("flags", JSONArray().put(true))
        }

        // When / Then
        assertEquals(1, valid(body).items.size)
    }

    @Test
    fun `should read an explicit null for an optional member as absent`() {
        // Given
        val body = body(
            imageItem().put("thumb", JSONObject.NULL),
            fileItem().put("filename", JSONObject.NULL),
            voiceItem().put("waveform", JSONObject.NULL),
            text = null,
        ).put("text", JSONObject.NULL)

        // When
        val descriptor = valid(body)

        // Then
        assertNull(descriptor.text)
        assertNull(descriptor.items[0].thumbnail)
        assertNull(descriptor.items[1].filename)
        assertNull(descriptor.items[2].waveform)
    }

    @Test
    fun `should read an empty caption as no caption`() {
        assertNull(valid(body(imageItem(), text = "")).text)
    }

    @Test
    fun `should keep only the members that mean something for the kind`() {
        // Given members that belong to other kinds, some of them invalid
        val body = body(
            voiceItem().put("filename", "voice.m4a").put("thumb", "!!").put("width", -5),
            imageItem().put("waveform", "AA").put("duration_ms", 0).put("filename", "x.jpg"),
            fileItem().put("thumb", b64(THUMB)).put("width", 99_999),
        )

        // When
        val descriptor = valid(body)

        // Then
        val (voice, image, file) = descriptor.items
        assertNull(voice.filename)
        assertNull(voice.thumbnail)
        assertNull(voice.width)
        assertNull(image.waveform)
        assertNull(image.durationMs)
        assertNull(image.filename)
        assertNull(file.thumbnail)
        assertNull(file.width)
    }

    @Test
    fun `should sanitise the filename the sender gave`() {
        val descriptor = valid(body(fileItem().put("filename", "invoice‮fdp.exe")))

        assertEquals("invoicefdp.exe", descriptor.items.single().filename)
    }

    @Test
    fun `should keep keys, blob ids and digests out of toString`() {
        val descriptor = valid(body(fileItem().put("filename", "secret plans.pdf"), text = "private caption"))

        val printed = descriptor.toString() + descriptor.items.single().toString()

        listOf(BLOB, KEY, DIGEST, "secret plans", "private caption").forEach { assertFalse(it, printed.contains(it)) }
    }

    // the body

    @Test
    fun `should accept a body of exactly 65 536 bytes and refuse 65 537`() {
        // Given bodies written out in compact form, padded with an unknown member to an exact size
        val exact = sizedBody(65_536)
        val over = sizedBody(65_537)

        // When / Then
        assertTrue(parseArrived(exact) is DescriptorParseResult.Valid)
        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.BODY_TOO_LARGE), parseArrived(over))
    }

    @Test
    fun `should hold a body to the size it arrived at when a fraction is longer than org json keeps`() {
        // Given a body that is valid but for an unknown member of `0.` and 70 000 digits, about
        // 70 KB as Navia hands it over, which org.json reads as the Double 0.0
        val text = """{"v":1,"items":[${compact(imageItem())}],"pad":0.${"0".repeat(69_999)}1}"""
        assertTrue(utf8Size(text) > 65_536)
        assertTrue("org.json kept the digits", compactSize(JSONObject(text)) < 1_000)

        // When / Then
        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.BODY_TOO_LARGE), parseArrived(text))
    }

    @Test
    fun `should hold a body to the size it arrived at when its integers are beyond a long`() {
        // Given 250 unknown members of 301-digit integers, about 77 KB as Navia hands them over;
        // org.json reads each as a Double it writes back in seven characters. Each stays within
        // 308 digits, a finite Double, which org.json accepts as a member.
        val text = sizedBody(bytes = null, members = longIntegerMembers(250))
        assertTrue(utf8Size(text) > 65_536)
        assertTrue("org.json kept the digits", compactSize(JSONObject(text)) < 10_000)

        // When / Then
        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.BODY_TOO_LARGE), parseArrived(text))
    }

    @Test
    fun `should accept long numbers in a body that arrived within 65 536 bytes`() {
        // Given 200 unknown members of 301-digit integers and a fraction of 1 000 digits, about
        // 63 KB, padded to an exact size
        val numbers = longIntegerMembers(200) + ""","ratio":0.${"7".repeat(1_000)}"""
        val exact = sizedBody(65_536, members = numbers)
        val over = sizedBody(65_537, members = numbers)

        // When
        val accepted = parseArrived(exact)

        // Then
        assertTrue("$accepted", accepted is DescriptorParseResult.Valid)
        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.BODY_TOO_LARGE), parseArrived(over))
    }

    @Test
    fun `should refuse a body size below zero`() {
        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.BODY_TOO_LARGE), codec.parse(body(imageItem()), -1, CaptionLimit.CHAT))
        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.BODY_TOO_LARGE), codec.parse(body(imageItem()), Int.MIN_VALUE, CaptionLimit.CHAT))
    }

    @Test
    fun `should refuse any version but the integer 1`() {
        listOf<Any>(2, 0, "1", 1.0, true).forEach { version ->
            assertInvalid(body(imageItem()).put("v", version), DescriptorRejection.VERSION)
        }
        assertInvalid(body(imageItem()).apply { remove("v") }, DescriptorRejection.VERSION)
    }

    @Test
    fun `should hold items to one to ten objects`() {
        assertInvalid(body(), DescriptorRejection.ITEMS)
        assertInvalid(body(*Array(11) { imageItem() }), DescriptorRejection.ITEMS)
        assertInvalid(body(imageItem()).put("items", imageItem()), DescriptorRejection.ITEMS)
        assertInvalid(body(imageItem()).apply { remove("items") }, DescriptorRejection.ITEMS)
        assertInvalid(body(imageItem()).put("items", JSONArray().put(imageItem()).put("image")), DescriptorRejection.ITEM, itemIndex = 1)

        assertEquals(10, valid(body(*Array(10) { fileItem() })).items.size)
    }

    @Test
    fun `should drop the whole message when one item fails`() {
        assertInvalid(body(imageItem(), fileItem().put("alg", "nyx-blob-2"), voiceItem()), DescriptorRejection.ALG, itemIndex = 1)
    }

    // the caption

    @Test
    fun `should hold the caption to 1 000 characters in chats and 16 000 in whistles`() {
        assertTrue(parse(body(imageItem(), text = "a".repeat(1_000)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        assertInvalid(body(imageItem(), text = "a".repeat(1_001)), DescriptorRejection.TEXT)

        assertTrue(parse(body(imageItem(), text = "a".repeat(16_000)), CaptionLimit.WHISTLE) is DescriptorParseResult.Valid)
        assertInvalid(body(imageItem(), text = "a".repeat(16_001)), DescriptorRejection.TEXT, limit = CaptionLimit.WHISTLE)
    }

    @Test
    fun `should count caption characters as Unicode scalar values on receipt`() {
        // 1 000 emoji are 2 000 UTF-16 units but 1 000 characters, as the gateway counts them
        assertTrue(parse(body(imageItem(), text = "😀".repeat(1_000)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        assertInvalid(body(imageItem(), text = "😀".repeat(1_001)), DescriptorRejection.TEXT)
    }

    @Test
    fun `should refuse a caption with NUL or of the wrong type`() {
        assertInvalid(body(imageItem(), text = "a\u0000b"), DescriptorRejection.TEXT)
        assertInvalid(body(imageItem()).put("text", 5), DescriptorRejection.TEXT)
        assertInvalid(body(imageItem()).put("text", JSONArray().put("a")), DescriptorRejection.TEXT)
    }

    // missing members

    @Test
    fun `should refuse an item missing any required member`() {
        val required = mapOf(
            "kind" to DescriptorRejection.KIND,
            "media_type" to DescriptorRejection.MEDIA_TYPE,
            "blob" to DescriptorRejection.BLOB,
            "alg" to DescriptorRejection.ALG,
            "key" to DescriptorRejection.KEY,
            "digest" to DescriptorRejection.DIGEST,
            "size" to DescriptorRejection.SIZE,
            "padded_size" to DescriptorRejection.PADDED_SIZE,
            "width" to DescriptorRejection.DIMENSIONS,
            "height" to DescriptorRejection.DIMENSIONS,
        )
        required.forEach { (member, reason) ->
            assertInvalid(body(imageItem().apply { remove(member) }), reason, itemIndex = 0, message = member)
            assertInvalid(body(imageItem().put(member, JSONObject.NULL)), reason, itemIndex = 0, message = "$member null")
        }
        assertInvalid(body(videoItem().apply { remove("width") }), DescriptorRejection.DIMENSIONS, itemIndex = 0)
        assertInvalid(body(videoItem().apply { remove("duration_ms") }), DescriptorRejection.DURATION, itemIndex = 0)
        assertInvalid(body(voiceItem().apply { remove("duration_ms") }), DescriptorRejection.DURATION, itemIndex = 0)
    }

    // kind and media type

    @Test
    fun `should refuse an unknown kind`() {
        listOf("sticker", "IMAGE", "Image", "", "location").forEach {
            assertInvalid(body(imageItem().put("kind", it)), DescriptorRejection.KIND, itemIndex = 0, message = it)
        }
        assertInvalid(body(imageItem().put("kind", 1)), DescriptorRejection.KIND, itemIndex = 0)
    }

    @Test
    fun `should accept only the media types each media kind allows`() {
        listOf("image/png", "image/gif", "image/webp", "image/apng").forEach {
            assertTrue(it, parse(body(imageItem().put("media_type", it)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        }

        listOf("image/heic", "image/avif", "image/x-icon", "image/svg+xml", "IMAGE/JPEG", "image/jpeg; q=1", "text/html").forEach {
            assertInvalid(body(imageItem().put("media_type", it)), DescriptorRejection.MEDIA_TYPE, itemIndex = 0, message = it)
        }
        listOf("video/quicktime", "video/webm", "audio/mp4").forEach {
            assertInvalid(body(videoItem().put("media_type", it)), DescriptorRejection.MEDIA_TYPE, itemIndex = 0, message = it)
        }
        listOf("audio/mpeg", "audio/ogg", "video/mp4").forEach {
            assertInvalid(body(voiceItem().put("media_type", it)), DescriptorRejection.MEDIA_TYPE, itemIndex = 0, message = it)
        }
    }

    @Test
    fun `should accept any lowercase type and subtype for a file and nothing else`() {
        listOf("application/pdf", "image/svg+xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "x-a/b", "a/" + "b".repeat(125)).forEach {
            assertTrue(it, parse(body(fileItem().put("media_type", it)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        }
        listOf(
            "Application/PDF", "text/plain; charset=utf-8", "text/plain;", "application", "/pdf", "application/", "a/b/c",
            "a b/c", "a/" + "b".repeat(126), "", "аpplication/pdf", ".a/b", "a/-b",
        ).forEach {
            assertInvalid(body(fileItem().put("media_type", it)), DescriptorRejection.MEDIA_TYPE, itemIndex = 0, message = it)
        }
    }

    // ids, keys and digests

    @Test
    fun `should hold the blob id to 22 base64url characters encoding 16 bytes`() {
        listOf(
            BLOB.dropLast(1), BLOB + "A", BLOB.replaceRange(0, 1, "+"), BLOB.replaceRange(0, 1, "/"), BLOB.dropLast(2) + "==",
            // non-ASCII look-alikes: fullwidth A, an Arabic-Indic digit, a Cyrillic a
            BLOB.replaceRange(0, 1, "Ａ"), BLOB.replaceRange(0, 1, "٣"), BLOB.replaceRange(0, 1, "а"),
            // the last character carries bits beyond 128
            BLOB.dropLast(1) + "h",
        ).forEach {
            assertInvalid(body(imageItem().put("blob", it)), DescriptorRejection.BLOB, itemIndex = 0, message = it)
        }
        assertInvalid(body(imageItem().put("blob", 12345)), DescriptorRejection.BLOB, itemIndex = 0)
    }

    @Test
    fun `should hold the key and digest to 32 bytes of canonical base64url`() {
        val bad = { value: String ->
            listOf(
                value.dropLast(1),
                value + "A",
                "$value=",
                value.replaceRange(5, 6, "+"),
                value.replaceRange(5, 6, "é"),
                value.dropLast(1) + "d",
                b64(ByteArray(31)),
                b64(ByteArray(33)),
            )
        }
        bad(KEY).forEach { assertInvalid(body(imageItem().put("key", it)), DescriptorRejection.KEY, itemIndex = 0, message = it) }
        bad(DIGEST).forEach { assertInvalid(body(imageItem().put("digest", it)), DescriptorRejection.DIGEST, itemIndex = 0, message = it) }
    }

    @Test
    fun `should refuse any alg but nyx-blob-1`() {
        listOf("nyx-blob-2", "NYX-BLOB-1", "aes-256-gcm", "").forEach {
            assertInvalid(body(imageItem().put("alg", it)), DescriptorRejection.ALG, itemIndex = 0, message = it)
        }
    }

    // sizes

    @Test
    fun `should accept sizes from zero to the 100 MiB cap`() {
        assertTrue(parse(body(fileItem().put("size", 0).put("padded_size", 0)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        assertTrue(parse(body(fileItem().put("size", 104_857_600L).put("padded_size", 104_857_600L)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        // any padded size at or above the size is accepted, not only the size class of the size
        assertTrue(parse(body(fileItem().put("size", 10).put("padded_size", 2_097_152)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
    }

    @Test
    fun `should refuse sizes the format cannot hold`() {
        assertInvalid(body(fileItem().put("size", -1)), DescriptorRejection.SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("size", 30_721)), DescriptorRejection.SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("size", "30000")), DescriptorRejection.SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("size", 30_000.0)), DescriptorRejection.SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("size", 1.5)), DescriptorRejection.SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("size", true)), DescriptorRejection.SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("padded_size", 104_857_601L).put("size", 1)), DescriptorRejection.PADDED_SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("padded_size", -1)), DescriptorRejection.PADDED_SIZE, itemIndex = 0)
        assertInvalid(body(fileItem().put("padded_size", Long.MAX_VALUE)), DescriptorRejection.PADDED_SIZE, itemIndex = 0)
    }

    @Test
    fun `should refuse an integer too large for a long`() {
        val text = compact(body(fileItem())).replace("\"size\":30000", "\"size\":100000000000000000000")

        assertEquals(DescriptorParseResult.Invalid(DescriptorRejection.SIZE, 0), parseArrived(text))
    }

    @Test
    fun `should hold width and height to 1 through 16 384`() {
        assertTrue(parse(body(imageItem().put("width", 16_384).put("height", 1)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        listOf(0, -1, 16_385, 1.5).forEach {
            assertInvalid(body(imageItem().put("width", it)), DescriptorRejection.DIMENSIONS, itemIndex = 0, message = "$it")
            assertInvalid(body(videoItem().put("height", it)), DescriptorRejection.DIMENSIONS, itemIndex = 0, message = "$it")
        }
    }

    @Test
    fun `should hold durations to 30 minutes for voice and three hours for video`() {
        assertTrue(parse(body(voiceItem().put("duration_ms", 1_800_000)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        assertTrue(parse(body(videoItem().put("duration_ms", 10_800_000)), CaptionLimit.CHAT) is DescriptorParseResult.Valid)

        assertInvalid(body(voiceItem().put("duration_ms", 1_800_001)), DescriptorRejection.DURATION, itemIndex = 0)
        assertInvalid(body(voiceItem().put("duration_ms", 0)), DescriptorRejection.DURATION, itemIndex = 0)
        assertInvalid(body(videoItem().put("duration_ms", 10_800_001)), DescriptorRejection.DURATION, itemIndex = 0)
        assertInvalid(body(videoItem().put("duration_ms", "95000")), DescriptorRejection.DURATION, itemIndex = 0)
    }

    // thumbnails and waveforms

    @Test
    fun `should accept a baseline JPEG thumbnail of up to 2 048 bytes and 128 px`() {
        val largest = jpegOfSize(2_048, width = 128, height = 128)

        val descriptor = valid(body(imageItem().put("thumb", b64(largest)), videoItem().put("thumb", b64(THUMB))))

        assertArrayEquals(largest, descriptor.items[0].thumbnail)
        assertArrayEquals(THUMB, descriptor.items[1].thumbnail)
    }

    @Test
    fun `should refuse an oversize or malformed thumbnail`() {
        val cases = mapOf(
            "2 049 bytes" to b64(jpegOfSize(2_049, width = 64, height = 64)),
            "129 px wide" to b64(TestJpeg.header(width = 129, height = 10)),
            "129 px high" to b64(TestJpeg.header(width = 10, height = 129)),
            "zero height" to b64(TestJpeg.header(width = 10, height = 0)),
            "progressive" to b64(TestJpeg.header(width = 64, height = 64, sofMarker = 0xC2)),
            "no frame" to b64(TestJpeg.header(width = 64, height = 64, withFrame = false)),
            "PNG" to b64(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
            "empty" to "",
            "not base64url" to "/9j/4AAQ",
            "padded" to b64(THUMB) + "=",
        )
        cases.forEach { (name, thumb) ->
            assertInvalid(body(imageItem().put("thumb", thumb)), DescriptorRejection.THUMBNAIL, itemIndex = 0, message = name)
        }
        assertInvalid(body(imageItem().put("thumb", 7)), DescriptorRejection.THUMBNAIL, itemIndex = 0)
    }

    @Test
    fun `should hold a waveform to 1 through 100 bytes`() {
        assertTrue(parse(body(voiceItem().put("waveform", b64(ByteArray(1)))), CaptionLimit.CHAT) is DescriptorParseResult.Valid)
        assertTrue(parse(body(voiceItem().put("waveform", b64(ByteArray(100)))), CaptionLimit.CHAT) is DescriptorParseResult.Valid)

        assertInvalid(body(voiceItem().put("waveform", "")), DescriptorRejection.WAVEFORM, itemIndex = 0)
        assertInvalid(body(voiceItem().put("waveform", b64(ByteArray(101)))), DescriptorRejection.WAVEFORM, itemIndex = 0)
        assertInvalid(body(voiceItem().put("waveform", "AA=")), DescriptorRejection.WAVEFORM, itemIndex = 0)
    }

    @Test
    fun `should refuse a filename that is not a string`() {
        assertInvalid(body(fileItem().put("filename", 42)), DescriptorRejection.FILENAME, itemIndex = 0)
    }

    // REFUSED items

    @Test
    fun `should refuse items of a kind this receiver does not take`() {
        val descriptor = valid(body(imageItem(), videoItem()))

        assertFalse(codec.isRefused(descriptor.items[0], setOf(AttachmentKind.IMAGE), fromOrganisationToSource = false))
        assertTrue(codec.isRefused(descriptor.items[1], setOf(AttachmentKind.IMAGE), fromOrganisationToSource = false))
    }

    @Test
    fun `should refuse an organisation item to a source unless it is an image of the fixed size class`() {
        val fixed = valid(body(imageItem().put("size", 1_500_000).put("padded_size", 2_097_152))).items.single()
        val otherSize = valid(body(imageItem())).items.single()
        val file = valid(body(fileItem().put("size", 1).put("padded_size", 2_097_152))).items.single()
        val all = AttachmentKind.entries.toSet()

        assertFalse(codec.isRefused(fixed, all, fromOrganisationToSource = true))
        assertTrue(codec.isRefused(otherSize, all, fromOrganisationToSource = true))
        assertTrue(codec.isRefused(file, all, fromOrganisationToSource = true))
        assertFalse(codec.isRefused(otherSize, all, fromOrganisationToSource = false))
    }

    // building

    @Test
    fun `should build a body that parses back to the same items`() {
        // Given
        val items = valid(body(imageItem(), fileItem(), voiceItem(), videoItem())).items

        // When
        val built = built(codec.build("caption", items, CaptionLimit.CHAT))

        // Then
        assertEquals(1, built.getInt("v"))
        val reparsed = valid(built)
        assertEquals("caption", reparsed.text)
        reparsed.items.zip(items).forEach { (after, before) ->
            assertEquals(before.kind, after.kind)
            assertEquals(before.mediaType, after.mediaType)
            assertEquals(before.blobId, after.blobId)
            assertArrayEquals(before.key, after.key)
            assertArrayEquals(before.digest, after.digest)
            assertEquals(before.size, after.size)
            assertEquals(before.paddedSize, after.paddedSize)
            assertEquals(before.width, after.width)
            assertEquals(before.height, after.height)
            assertEquals(before.durationMs, after.durationMs)
            assertArrayEquals(before.thumbnail, after.thumbnail)
            assertArrayEquals(before.waveform, after.waveform)
            assertEquals(before.filename, after.filename)
        }
        assertEquals("nyx-blob-1", built.getJSONArray("items").getJSONObject(0).getString("alg"))
    }

    @Test
    fun `should sanitise the filename and strip NUL from the caption before sending`() {
        val item = valid(body(fileItem())).items.single().copyWithFilename("../‮evil\u0000.pdf")

        val built = built(codec.build("a\u0000b", listOf(item), CaptionLimit.CHAT))

        assertEquals("ab", built.getString("text"))
        assertEquals("_evil.pdf", built.getJSONArray("items").getJSONObject(0).getString("filename"))
    }

    @Test
    fun `should leave thumbnails out when told to`() {
        val items = valid(body(imageItem(), videoItem())).items

        val built = built(codec.build(null, items, CaptionLimit.CHAT, includeThumbnails = false))

        assertFalse(built.has("text"))
        val array = built.getJSONArray("items")
        (0 until array.length()).forEach { assertFalse(array.getJSONObject(it).has("thumb")) }
    }

    @Test
    fun `should write the chat's timer the way a receiver reads it`() {
        val items = valid(body(imageItem())).items

        val built = built(codec.build(null, items, CaptionLimit.CHAT, timer = com.nyx.nyxchat.domain.control.ChatTimer(86_400, 3)))

        assertEquals(com.nyx.nyxchat.domain.control.ChatTimer(86_400, 3), valid(built).timer)
        assertFalse("not view-once unless asked", built.has("view_once"))
    }

    @Test
    fun `should write no timer for a chat that has had none`() {
        val built = built(codec.build(null, valid(body(imageItem())).items, CaptionLimit.CHAT))

        assertFalse(built.has("timer"))
        assertNull(valid(built).timer)
    }

    @Test
    fun `should build a view-once image that a receiver reads as view-once with no thumbnail`() {
        val items = valid(body(imageItem())).items
        assertNotNull("the fixture image has a thumbnail to drop", items.single().thumbnail)

        val built = built(codec.build(null, items, CaptionLimit.CHAT, viewOnce = true))

        assertTrue(built.getBoolean("view_once"))
        assertFalse(built.getJSONArray("items").getJSONObject(0).has("thumb"))
        assertTrue(valid(built).viewOnce)
    }

    @Test
    fun `should build a view-once video`() {
        val built = built(codec.build(null, valid(body(videoItem())).items, CaptionLimit.CHAT, viewOnce = true))

        assertTrue(valid(built).viewOnce)
    }

    @Test
    fun `should refuse to build a view-once message a receiver would drop`() {
        val image = valid(body(imageItem())).items.single()
        val file = valid(body(fileItem())).items.single()

        assertThrows(IllegalArgumentException::class.java) { codec.build(null, listOf(image, image), CaptionLimit.CHAT, viewOnce = true) }
        assertThrows(IllegalArgumentException::class.java) { codec.build("caption", listOf(image), CaptionLimit.CHAT, viewOnce = true) }
        assertThrows(IllegalArgumentException::class.java) { codec.build(null, listOf(file), CaptionLimit.CHAT, viewOnce = true) }
    }

    @Test
    fun `should drop thumbnails last item first until the body fits 24 576 bytes`() {
        // Given ten images with the largest thumbnails, about 2.7 KiB each in base64url
        val thumb = jpegOfSize(2_048, width = 128, height = 128)
        val items = valid(body(*Array(10) { imageItem().put("thumb", b64(thumb)) })).items

        // When
        val built = built(codec.build(null, items, CaptionLimit.CHAT))

        // Then the first items keep theirs and the last lose theirs
        val array = built.getJSONArray("items")
        val kept = (0 until 10).map { array.getJSONObject(it).has("thumb") }
        val firstDropped = kept.indexOf(false)
        assertTrue(firstDropped in 1..9)
        assertTrue(kept.subList(0, firstDropped).all { it })
        assertTrue(kept.subList(firstDropped, 10).none { it })
        assertTrue(compactSize(built) <= 24_576)
        // and keeping one more would have gone over
        val oneMore = JSONObject(built.toString()).also {
            it.getJSONArray("items").getJSONObject(firstDropped).put("thumb", b64(thumb))
        }
        assertTrue(compactSize(oneMore) > 24_576)
    }

    @Test
    fun `should report a body that stays too large without thumbnails`() {
        // Given a whistle caption of 16 000 three-byte characters, 48 000 bytes on its own
        val items = valid(body(imageItem())).items

        // When
        val result = codec.build("€".repeat(16_000), items, CaptionLimit.WHISTLE)

        // Then
        assertEquals(DescriptorBuildResult.TooLarge, result)
    }

    @Test
    fun `should refuse to build what receivers would drop`() {
        val image = valid(body(imageItem())).items.single()

        assertThrows(IllegalArgumentException::class.java) { codec.build(null, emptyList(), CaptionLimit.CHAT) }
        assertThrows(IllegalArgumentException::class.java) { codec.build(null, List(11) { image }, CaptionLimit.CHAT) }
        assertThrows(IllegalArgumentException::class.java) { codec.build("a".repeat(1_001), listOf(image), CaptionLimit.CHAT) }
        // composers count UTF-16 units, which is stricter than the receiver's count
        assertThrows(IllegalArgumentException::class.java) { codec.build("😀".repeat(501), listOf(image), CaptionLimit.CHAT) }
        assertThrows(IllegalArgumentException::class.java) {
            codec.build(null, listOf(image.copyWithMediaType("image/heic")), CaptionLimit.CHAT)
        }
    }

    // the compact size

    @Test
    fun `should measure a body as its compact UTF-8 form`() {
        // Written the way serde_json writes compact JSON: only `"`, `\` and the C0 controls are
        // escaped, and DEL and U+2028 travel as themselves.
        listOf(
            "{\"a\":\"quote\\\" backslash\\\\ slash/ newline\\n tab\\t ctrl\\u0001 del\u007f\"}",
            "{\"é\":\"€😀\",\"line\":\" \",\"n\":-12,\"t\":true,\"f\":false,\"z\":null}",
            "{\"nested\":{\"list\":[1,[2,{\"x\":\"y\"}],[]],\"empty\":{}},\"big\":9007199254740993}",
            "{}",
        ).forEach { text ->
            assertEquals(text, text.toByteArray(Charsets.UTF_8).size, CompactJsonSize.of(JSONObject(text), limit = 1_000_000))
        }
    }

    @Test
    fun `should stop measuring once a body passes the limit`() {
        val text = """{"a":"${"x".repeat(1_000)}"}"""

        assertTrue(CompactJsonSize.of(JSONObject(text), limit = 100) > 100)
    }

    @Test
    fun `should count a number org json does not keep as written as over the limit`() {
        // org.json reads a fraction, an exponent and an integer beyond a Long as a Double, whose
        // text is not the one that arrived: 1 followed by 300 zeros comes back as 1.0E300
        listOf(
            """{"ratio":0.75}""",
            """{"n":1${"0".repeat(300)}}""",
            """{"list":[1e3]}""",
            """{"nested":{"x":-0.0}}""",
        ).forEach { text ->
            assertTrue(text, CompactJsonSize.of(JSONObject(text), limit = 1_000_000) > 1_000_000)
        }
    }

    @Test
    fun `should refuse a limit with no number above it`() {
        assertThrows(IllegalArgumentException::class.java) { CompactJsonSize.of(JSONObject(), Int.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { CompactJsonSize.of(JSONObject(), -1) }
    }

    // view_once and timer

    @Test
    fun `should read a view-once image and discard its thumbnail`() {
        val descriptor = valid(body(imageItem()).put("view_once", true))

        assertTrue(descriptor.viewOnce)
        assertNull("the preview of a view-once item is never kept", descriptor.items.single().thumbnail)
    }

    @Test
    fun `should read a view-once video`() {
        assertTrue(valid(body(videoItem()).put("view_once", true)).viewOnce)
    }

    @Test
    fun `should read view_once false as a normal message that keeps its thumbnail`() {
        val descriptor = valid(body(imageItem()).put("view_once", false))

        assertFalse(descriptor.viewOnce)
        assertNotNull(descriptor.items.single().thumbnail)
    }

    @Test
    fun `should drop a view-once message of any other shape whole`() {
        assertInvalid(body(imageItem(), imageItem()).put("view_once", true), DescriptorRejection.VIEW_ONCE)
        assertInvalid(body(imageItem(), text = "caption").put("view_once", true), DescriptorRejection.VIEW_ONCE)
        assertInvalid(body(fileItem()).put("view_once", true), DescriptorRejection.VIEW_ONCE)
        assertInvalid(body(voiceItem()).put("view_once", true), DescriptorRejection.VIEW_ONCE)
        assertInvalid(body(imageItem()).put("view_once", true), DescriptorRejection.VIEW_ONCE, limit = CaptionLimit.WHISTLE)
    }

    @Test
    fun `should drop a view_once that is not a boolean`() {
        assertInvalid(body(imageItem()).put("view_once", 1), DescriptorRejection.VIEW_ONCE)
        assertInvalid(body(imageItem()).put("view_once", "true"), DescriptorRejection.VIEW_ONCE)
    }

    @Test
    fun `should read every view_once descriptor the shared fixture lists as it says`() {
        val fixture = JSONObject(
            checkNotNull(javaClass.getResourceAsStream("/control_frames_fixture.json")) { "the shared fixture is missing" }.use { String(it.readBytes(), Charsets.UTF_8) },
        )
        val cases = fixture.getJSONArray("view_once")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.getString("name")
            val limit = if (case.getString("thread") == "whistle") CaptionLimit.WHISTLE else CaptionLimit.CHAT

            val result = parse(case.getJSONObject("body"), limit)

            assertEquals(name, case.getBoolean("valid"), result is DescriptorParseResult.Valid)
            if (result is DescriptorParseResult.Valid) {
                assertEquals(name, case.getBoolean("view_once"), result.descriptor.viewOnce)
                assertEquals(name, case.getBoolean("thumb_kept"), result.descriptor.items.single().thumbnail != null)
            } else {
                assertEquals(name, DescriptorRejection.VIEW_ONCE, (result as DescriptorParseResult.Invalid).reason)
            }
        }
    }

    @Test
    fun `should read the timer of a message and clamp it`() {
        assertEquals(ChatTimer(86_400, 3), valid(body(imageItem()).put("timer", JSONObject().put("secs", 86_400).put("rev", 3))).timer)
        assertEquals(ChatTimer(30, 3), valid(body(imageItem()).put("timer", JSONObject().put("secs", 5).put("rev", 3))).timer)
        assertEquals(ChatTimer(2_419_200, 3), valid(body(imageItem()).put("timer", JSONObject().put("secs", 99_999_999).put("rev", 3))).timer)
    }

    @Test
    fun `should not fail a descriptor over a timer it cannot read`() {
        assertNull(valid(body(imageItem()).put("timer", JSONObject().put("secs", "60").put("rev", 3))).timer)
        assertNull(valid(body(imageItem()).put("timer", "60")).timer)
        assertNull(valid(body(imageItem())).timer)
    }

    @Test
    fun `should ignore a timer in a whistle thread`() {
        assertNull(valid(body(imageItem()).put("timer", JSONObject().put("secs", 60).put("rev", 1)), CaptionLimit.WHISTLE).timer)
    }

    /**
     * [codec]'s parse of [body] with the size Navia would report for it: its compact text as
     * UTF-8. Every member of these bodies is one `org.json` writes back as it was built.
     */
    private fun parse(body: JSONObject, limit: CaptionLimit = CaptionLimit.CHAT) = codec.parse(body, compactSize(body), limit)

    /** [codec]'s parse of [text] as the FFI hands it over: parsed by `org.json`, measured as it arrived. */
    private fun parseArrived(text: String, limit: CaptionLimit = CaptionLimit.CHAT) = codec.parse(JSONObject(text), utf8Size(text), limit)

    private fun valid(body: JSONObject, limit: CaptionLimit = CaptionLimit.CHAT): AttachmentDescriptor {
        val result = parse(body, limit)
        assertTrue("expected a valid descriptor, got $result", result is DescriptorParseResult.Valid)
        return (result as DescriptorParseResult.Valid).descriptor
    }

    private fun built(result: DescriptorBuildResult): JSONObject {
        assertTrue("expected a built descriptor, got $result", result is DescriptorBuildResult.Built)
        return (result as DescriptorBuildResult.Built).body
    }

    private fun assertInvalid(
        body: JSONObject,
        reason: DescriptorRejection,
        itemIndex: Int? = null,
        limit: CaptionLimit = CaptionLimit.CHAT,
        message: String = reason.name,
    ) {
        assertEquals(message, DescriptorParseResult.Invalid(reason, itemIndex), parse(body, limit))
    }

    private fun body(vararg items: JSONObject, text: String? = null): JSONObject = JSONObject().apply {
        put("v", 1)
        if (text != null) put("text", text)
        put("items", JSONArray().apply { items.forEach { put(it) } })
    }

    private fun imageItem() = JSONObject()
        .put("kind", "image")
        .put("media_type", "image/jpeg")
        .put("blob", BLOB)
        .put("alg", "nyx-blob-1")
        .put("key", KEY)
        .put("digest", DIGEST)
        .put("size", 482_113)
        .put("padded_size", 483_328)
        .put("width", 1_920)
        .put("height", 1_440)
        .put("thumb", b64(THUMB))

    private fun fileItem() = JSONObject()
        .put("kind", "file")
        .put("media_type", "application/pdf")
        .put("filename", "Q3 report.pdf")
        .put("blob", "iy7Z1u_E9jHEhjwiMU7tpg")
        .put("alg", "nyx-blob-1")
        .put("key", "eE32g8w87jw06pmft45JT61b-NaNkssqsFg0fl56Mdc")
        .put("digest", "vliIjxcud2JJAaIEwZgq-SwF3GKgXbMoOl8RdOZaros")
        .put("size", 30_000)
        .put("padded_size", 30_720)

    private fun voiceItem() = JSONObject()
        .put("kind", "voice")
        .put("media_type", "audio/mp4")
        .put("blob", BLOB)
        .put("alg", "nyx-blob-1")
        .put("key", KEY)
        .put("digest", DIGEST)
        .put("size", 29_600)
        .put("padded_size", 30_720)
        .put("duration_ms", 7_400)
        .put("waveform", b64(ByteArray(64) { it.toByte() }))

    private fun videoItem() = JSONObject()
        .put("kind", "video")
        .put("media_type", "video/mp4")
        .put("blob", BLOB)
        .put("alg", "nyx-blob-1")
        .put("key", KEY)
        .put("digest", DIGEST)
        .put("size", 9_000_000)
        .put("padded_size", 9_175_040)
        .put("width", 1_280)
        .put("height", 720)
        .put("duration_ms", 95_000)

    /**
     * A compact body text: one image item, then [members] as written, then an unknown string
     * member that pads the text to exactly [bytes] bytes. A null [bytes] leaves the padding out.
     */
    private fun sizedBody(bytes: Int?, members: String = ""): String {
        val base = """{"v":1,"items":[${compact(imageItem())}]$members}"""
        if (bytes == null) return base
        // `,"pad":""` adds nine bytes around the padding
        val pad = bytes - utf8Size(base) - 9
        val text = base.dropLast(1) + ""","pad":"${"x".repeat(pad)}"}"""
        assertEquals(bytes, utf8Size(text))
        return text
    }

    /** [count] unknown members, each a 301-digit integer, as compact text with a leading comma. */
    private fun longIntegerMembers(count: Int) = (0 until count).joinToString("") { ""","n$it":${"9".repeat(301)}""" }

    /** `org.json` escapes `/`; nothing in these items needs any other escape. */
    private fun compact(json: JSONObject) = json.toString().replace("\\/", "/")

    private fun compactSize(json: JSONObject) = utf8Size(compact(json))

    private fun utf8Size(text: String) = text.toByteArray(Charsets.UTF_8).size

    private fun jpegOfSize(bytes: Int, width: Int, height: Int): ByteArray {
        val bare = TestJpeg.header(width, height).size
        // a comment segment adds four bytes of marker and length around its payload
        return TestJpeg.header(width, height, padding = bytes - bare - 4).also { assertEquals(bytes, it.size) }
    }

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun AttachmentDescriptorItem.copyWithFilename(name: String) = AttachmentDescriptorItem(
        kind, mediaType, blobId, key, digest, size, paddedSize, width, height, durationMs, thumbnail, waveform, filename = name,
    )

    private fun AttachmentDescriptorItem.copyWithMediaType(type: String) = AttachmentDescriptorItem(
        kind, type, blobId, key, digest, size, paddedSize, width, height, durationMs, thumbnail, waveform, filename,
    )

    private companion object {
        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
        const val KEY = "IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc"
        const val DIGEST = "0EzqLI0KSMAXuh09IQHD1nDfY5H7837mUxm8pQ0jLzc"
        val THUMB: ByteArray = TestJpeg.header(width = 128, height = 96)
    }
}
