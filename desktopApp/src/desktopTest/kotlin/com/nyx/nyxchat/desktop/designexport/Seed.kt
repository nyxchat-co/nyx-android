package com.nyx.nyxchat.desktop.designexport

import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.security.FakeDeviceSecretStore
import com.nyx.nyxchat.desktop.testComponent
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import kotlinx.coroutines.runBlocking
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

internal const val PIN = "123456"

/** A data directory with a vault, so the key gate opens, and an account named "Me"; every name in it is made up. */
internal class World(label: String) {
    val root: File = Files.createTempDirectory("nyx-design-$label").toFile()
    val secrets = FakeDeviceSecretStore()
    var component: DesktopComponent = testComponent(root, secrets)
        private set

    fun open() = runBlocking {
        component.pinProtector.protect(PIN)
        component.users.saveOnboardingProfile("Me", null, biometricsEnabled = false)
    }

    /** The same data directory started again: the vault is closed and the lock screen asks for the PIN. */
    fun restart() {
        component.openFiles.closeAll()
        component = testComponent(root, secrets)
    }

    fun close() {
        component.openFiles.closeAll()
        root.deleteRecursively()
    }

    private inline fun <reified T : Any> dao(): T {
        val models = listOf(ChatsViewModel::class.java)
        for (type in models) findDependency(component.viewModel(type), T::class.java)?.let { return it }
        error("No ${T::class.java.simpleName} reachable from the view models")
    }

    fun seed() = runBlocking {
        val conversations = dao<ConversationDao>()
        val messages = dao<MessageDao>()
        val attachments = dao<AttachmentDao>()
        val contacts = dao<ContactDao>()
        for (chat in Fake.chats()) {
            conversations.insertConversation(ConversationMapper.toEntity(chat.conversation))
            chat.messages.forEach { messages.insertNewMessage(MessageMapper.toEntity(it)) }
        }
        attachments.insertAttachments(Fake.attachments())
        Fake.previews().forEach { attachments.insertPreview(it) }
        Fake.reactions().forEach { messages.upsertReaction(it) }
        contacts.insertContacts(Fake.contacts())
    }
}

internal class FakeChat(val conversation: Conversation, val messages: List<Message>)

/** Neutral people and talk: first names, a team, short sentences, no real identifiers. */
internal object Fake {
    const val ME = "me-1"
    private val now = System.currentTimeMillis()
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    val people = listOf("Alex", "Sam", "Jordan", "Taylor", "Riley", "Casey", "Morgan", "Jamie")

    private fun person(name: String) = "${name.lowercase()}-1"

    private fun participants(vararg names: String) = listOf(Participant(ME, "Me", null, ParticipantRole.OWNER, now - 30 * DAY, true)) +
        names.map { Participant(person(it), it, null, ParticipantRole.MEMBER, now - 30 * DAY, false) }

    private fun conversation(
        id: String,
        name: String?,
        type: ConversationType,
        members: List<Participant>,
        last: Message?,
        unread: Int = 0,
        pinned: Boolean = false,
        mutedUntil: Long? = null,
        archived: Boolean = false,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        draft: String? = null,
        updated: Long = last?.timestamp ?: now,
    ) = Conversation(
        id = id, name = name, participants = members, lastMessage = last, unreadCount = unread, isPinned = pinned,
        createdAt = now - 30 * DAY, updatedAt = updated, type = type, status = status, avatarUrl = null,
        mutedUntil = mutedUntil, isArchived = archived, draftText = draft, draftAt = draft?.let { now },
    )

    private fun text(id: String, chat: String, sender: String, body: String, ago: Long, status: MessageStatus = MessageStatus.READ, reply: ReplyTo? = null) =
        Message(id, chat, sender, body, now - ago, status, MessageType.TEXT, replyTo = reply)

    val alexChat = "chat-alex"
    val teamChat = "chat-team"

    fun chats(): List<FakeChat> {
        val alex = listOf(
            text("a1", alexChat, person("Alex"), "Morning! Did you see the new mockups?", 2 * DAY + 3 * HOUR),
            text("a2", alexChat, ME, "Not yet, sending me the link?", 2 * DAY + 2 * HOUR),
            text("a3", alexChat, person("Alex"), "Here you go. I like the second direction more.", DAY + 5 * HOUR),
            text("a4", alexChat, ME, "Agreed, the spacing feels calmer.", DAY + 4 * HOUR, MessageStatus.DELIVERED),
            text("a5", alexChat, person("Alex"), "Sounds good, I will update the file tonight.", 3 * HOUR),
            text("a6", alexChat, ME, "Perfect.", 3 * HOUR - 2 * MINUTE, MessageStatus.DELIVERED, ReplyTo("a5", person("Alex"), ReplyKind.TEXT, "Sounds good, I will update the file tonight.")),
            Message("a7", alexChat, person("Alex"), "", now - 2 * HOUR, MessageStatus.DELIVERED, MessageType.IMAGE),
            Message("a8", alexChat, person("Alex"), "", now - 100 * MINUTE, MessageStatus.DELIVERED, MessageType.AUDIO),
            Message("a9", alexChat, ME, "", now - 90 * MINUTE, MessageStatus.DELIVERED, MessageType.FILE),
            text("a10", alexChat, person("Alex"), "Thanks! See you at six?", 20 * MINUTE, MessageStatus.DELIVERED),
            text("a11", alexChat, ME, "Sending this one now", 2 * MINUTE, MessageStatus.SENDING),
        )
        val team = listOf(
            text("t1", teamChat, person("Sam"), "Kickoff notes are in the shared folder.", DAY + HOUR),
            text("t2", teamChat, person("Jordan"), "Thanks Sam. I will add the open questions.", DAY),
            text("t3", teamChat, ME, "Can we move the review to Thursday?", 5 * HOUR, MessageStatus.DELIVERED),
            text("t4", teamChat, person("Taylor"), "Thursday works for me.", 4 * HOUR),
            text("t5", teamChat, person("Sam"), "Same here. Booking the room.", 25 * MINUTE),
        )
        val noteTime = now - 6 * HOUR
        return listOf(
            FakeChat(conversation(alexChat, "Alex", ConversationType.DIRECT, participants("Alex"), alex.last { it.id == "a10" }, unread = 3, updated = now - 20 * MINUTE), alex),
            FakeChat(conversation(teamChat, "Design team", ConversationType.GROUP, participants("Sam", "Jordan", "Taylor", "Riley"), team.last(), unread = 12, pinned = true, updated = now - 25 * MINUTE), team),
            single("chat-sam", "Sam", "Lunch tomorrow?", 3 * HOUR, pinned = true),
            single("chat-jordan", "Jordan", "I will send the files later", 5 * HOUR, mutedUntil = Long.MAX_VALUE),
            single("chat-taylor", "Taylor", "Thanks, that helps a lot", 2 * DAY, archived = true),
            single("chat-riley", "Riley", "See you Friday", DAY + 2 * HOUR, draft = "Friday works, I will bring"),
            single("chat-casey", "Casey", "Invitation sent", 2 * DAY + HOUR, status = ConversationStatus.PENDING),
            FakeChat(
                conversation("chat-note", null, ConversationType.NOTE_TO_SELF, participants(), text("n1", "chat-note", ME, "Buy coffee beans", 6 * HOUR), updated = noteTime),
                listOf(text("n1", "chat-note", ME, "Buy coffee beans", 6 * HOUR)),
            ),
            FakeChat(
                conversation("chat-weekend", "Weekend plans", ConversationType.GROUP, participants("Morgan", "Jamie"), text("w1", "chat-weekend", person("Morgan"), "Who is driving?", 4 * DAY), unread = 1, updated = now - 4 * DAY),
                listOf(text("w1", "chat-weekend", person("Morgan"), "Who is driving?", 4 * DAY)),
            ),
        )
    }

    private fun single(
        id: String,
        name: String,
        last: String,
        ago: Long,
        pinned: Boolean = false,
        mutedUntil: Long? = null,
        archived: Boolean = false,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        draft: String? = null,
    ): FakeChat {
        val message = text("$id-m", id, person(name), last, ago)
        return FakeChat(conversation(id, name, ConversationType.DIRECT, participants(name), message, pinned = pinned, mutedUntil = mutedUntil, archived = archived, status = status, draft = draft, updated = now - ago), listOf(message))
    }

    fun contacts() = people.map { ContactEntity("contact-${it.lowercase()}", it, "did:example:${it.lowercase()}") }

    fun attachments(): List<AttachmentEntity> = listOf(
        AttachmentEntity(
            id = "att-image", messageId = "a7", conversationId = alexChat, messageTimestamp = now - 2 * HOUR, itemIndex = 0, kind = "IMAGE",
            mediaType = "image/jpeg", filename = "mockup-b.jpg", size = 482_113, paddedSize = 524_288, width = 1600, height = 1000, transferState = "REMOTE",
        ),
        AttachmentEntity(
            id = "att-voice", messageId = "a8", conversationId = alexChat, messageTimestamp = now - 100 * MINUTE, itemIndex = 0, kind = "VOICE",
            mediaType = "audio/mp4", size = 41_000, paddedSize = 65_536, durationMs = 23_000, transferState = "REMOTE",
        ),
        AttachmentEntity(
            id = "att-file", messageId = "a9", conversationId = alexChat, messageTimestamp = now - 90 * MINUTE, itemIndex = 0, kind = "FILE",
            mediaType = "application/pdf", filename = "Project brief.pdf", size = 1_240_000, paddedSize = 1_310_720, transferState = "UPLOADED",
        ),
    )

    fun previews() = listOf(
        AttachmentPreviewEntity("att-image", thumb = gradientJpeg()),
        AttachmentPreviewEntity("att-voice", waveform = ByteArray(40) { (20 + (it * 37) % 70).toByte() }),
    )

    fun reactions() = listOf(
        MessageReactionEntity("a5", ME, "👍", now - 2 * HOUR),
        MessageReactionEntity("a3", person("Alex"), "❤️", now - DAY),
    )

    private fun gradientJpeg(): ByteArray {
        val image = BufferedImage(48, 30, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.paint = GradientPaint(0f, 0f, Color(0x3D5C93), 48f, 30f, Color(0xE8B86B))
        graphics.fillRect(0, 0, 48, 30)
        graphics.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
    }
}
