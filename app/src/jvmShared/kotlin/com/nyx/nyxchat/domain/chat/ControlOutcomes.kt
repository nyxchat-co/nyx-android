package com.nyx.nyxchat.domain.chat

/** What [com.nyx.nyxchat.domain.repository.ControlOutboxRepository.react] did. */
enum class ReactionOutcome {
    /** The reaction is ours now, an emoji set or replaced, and every recipient is owed it. */
    SET,

    /** The tap was on the emoji we held: the reaction is removed and every recipient is owed the removal. */
    REMOVED,

    /** Nothing was written: the message is gone, deleted or a line about the chat, the chat takes no reaction, or the emoji is not one. */
    REFUSED,
}

/** What [com.nyx.nyxchat.domain.repository.ControlOutboxRepository.editMessage] did. */
enum class EditOutcome {
    /** The text is replaced here and every recipient is owed the edit. */
    EDITED,

    /** The text is what the message holds; nothing was written. */
    UNCHANGED,

    /** The new text has nothing to read in it or is over the chat budget; nothing was written. */
    INVALID,

    /** Nothing was written: the message is not ours to edit now (see `EditRules`), or the chat takes no edit. */
    REFUSED,
}
