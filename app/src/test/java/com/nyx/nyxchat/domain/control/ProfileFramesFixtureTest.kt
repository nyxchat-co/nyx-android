package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.DidCommTypes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

/**
 * The `profile` and `group-info` codecs against the shared vectors
 * (`app/src/test/resources/profile_frames_fixture.json`, written by
 * `profile_frames_fixture_generator.py` and read byte for byte by nyx-ios): every frame to its
 * verdict, the register ordering and the revision a change is minted at.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ProfileFramesFixtureTest {

    private val text: String = checkNotNull(javaClass.getResourceAsStream("/$RESOURCE")) { "$RESOURCE missing" }.use { String(it.readBytes(), Charsets.UTF_8) }
    private val fixture = JSONObject(text)

    @Test
    fun `should pin the fixture bytes`() {
        assertEquals("the fixture changed: update the pin here and the iOS copy", FIXTURE_SHA256, sha256(text.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `should read every frame to the verdict the generator gave it`() {
        val frames = fixture.getJSONArray("frames")
        for (i in 0 until frames.length()) {
            val case = frames.getJSONObject(i)
            val label = case.getString("name")
            val body = case.opt("body") as? JSONObject
            val frame = when (case.getString("type")) {
                DidCommTypes.PROFILE -> ProfileCodec.parseProfile(body)
                DidCommTypes.GROUP_INFO -> ProfileCodec.parseGroupInfo(body)
                else -> error("unknown type in $label")
            }

            if (!case.getBoolean("valid")) {
                assertNull(label, frame)
                continue
            }
            val expect = case.getJSONObject("expect")
            assertNotNull(label, frame)
            assertEquals(label, expect.optString("group_id", "").ifEmpty { null }, frame!!.groupId)
            val name = expect.optJSONObject("name")
            assertEquals(label, name?.getLong("rev"), frame.name?.rev)
            assertEquals(label, name?.getString("value"), frame.name?.value)
            val avatar = expect.optJSONObject("avatar")
            assertEquals(label, avatar?.getLong("rev"), frame.avatar?.rev)
            assertEquals(label, avatar?.let { if (it.isNull("sha256")) null else it.getString("sha256") }, frame.avatar?.jpeg?.let(::sha256))
        }
    }

    @Test
    fun `should apply a register only above the stored revision`() {
        val cases = fixture.getJSONArray("supersedes")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)

            assertEquals(case.getString("name"), case.getBoolean("applies"), ProfileCodec.supersedes(case.getLong("incoming"), case.getLong("stored")))
        }
    }

    @Test
    fun `should mint the revision of a change the way the generator did`() {
        assertEquals(fixture.getJSONObject("limits").getLong("max_rev"), ProfileCodec.MAX_REV)
        assertEquals(fixture.getJSONObject("limits").getInt("max_avatar_bytes"), ProfileCodec.MAX_AVATAR_BYTES)
        val cases = fixture.getJSONArray("next_rev")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)

            assertEquals(case.getString("name"), if (case.isNull("expect")) null else case.getLong("expect"), ProfileCodec.nextRev(case.getLong("stored"), case.getLong("now_ms")))
        }
    }

    @Test
    fun `should build frames that read back to the same name and picture`() {
        val name = ProfileName(7, "Ana")
        val avatar = ProfileAvatar(8, byteArrayOf(-1, -40, -1, -32, 1, 2))

        val profile = JSONObject(ProfileCodec.profileFrameOf(name, avatar, "did:from", "did:to"))
        val groupInfo = JSONObject(ProfileCodec.groupInfoFrameOf("group-1", name, null, "did:from", "did:to"))
        val removal = JSONObject(ProfileCodec.profileFrameOf(null, ProfileAvatar(9, null), "did:from", "did:to"))

        assertEquals(DidCommTypes.PROFILE, profile.getString("type"))
        assertEquals(DidCommTypes.GROUP_INFO, groupInfo.getString("type"))
        assertEquals(name, ProfileCodec.parseProfile(profile.getJSONObject("body"))?.name)
        assertEquals("group-1", ProfileCodec.parseGroupInfo(groupInfo.getJSONObject("body"))?.groupId)
        assertEquals("did:to", profile.getJSONArray("to").getString(0))
        assertEquals(avatar.jpeg!!.toList(), ProfileCodec.parseProfile(profile.getJSONObject("body"))?.avatar?.jpeg?.toList())
        assertNull(ProfileCodec.parseGroupInfo(groupInfo.getJSONObject("body"))?.avatar)
        assertNull(ProfileCodec.parseProfile(removal.getJSONObject("body"))?.avatar?.jpeg)
        assertEquals(9L, ProfileCodec.parseProfile(removal.getJSONObject("body"))?.avatar?.rev)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val RESOURCE = "profile_frames_fixture.json"
        const val FIXTURE_SHA256 = "29471b5431c64d466c28c2d4fef52f648fa67bec737cc5b27603140b5f7a4748"
    }
}
