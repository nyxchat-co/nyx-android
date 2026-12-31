# Mailboxes at Maximum

At Maximum each chat has a DID and a link of its own, a mailbox, so that the mediator cannot tell that the chats belong to
one person. The link pair to a device of the account is a mailbox too when it was made at Maximum. Below Maximum nothing in
this document applies.

## Nothing on two mailboxes at once

No single event writes on, or dials, the mailboxes of several chats. A connection of the main socket, a frame in another
chat and a session that arrives say nothing about a chat, so none of them sends what that chat owes.

What a chat owes (its `sync` items, and the control frames from a mailbox: reactions, edits, pins, deletes, timers, names,
pictures, blocks) leaves on these triggers:

1. **Behind a user frame of that chat.** Nothing is dialled.
2. **Something the person does in that chat** that queues a control frame, a change in a group included: that chat's link
   may be dialled, as for a message. A note to self may dial the link pair. A leave sends what is still queued for the
   group first, since it drops the rest. A block is such an act, but it dials nothing: it goes while the link is up.
3. **The chat's own link authenticates**, for whatever reason: a wake, a send, the chat being opened, the sweep. Its
   sessions are served first, then its messages, oldest first, then its outboxes, and of those only what was queued before
   the link authenticated.

Anything queued while a link is up waits for the next of these. No timer sends it, so no frame answers a frame. No random
wait is added: the sweep already spreads the links.

Links that were kept waiting must not all dial in the second Tor or the network returns. The sweep and the catch-up after a
hit take no turn while Tor is down, a dial of theirs that does not come up is given up, and a link that waited for Tor takes
a gap of its own of 2 to 30 s after it, unless its chat is on screen or a call holds it.

A session that arrives on a mailbox is served whether or not the main socket is connected: an account whose DIDs are all
mailboxes has none.

A send into a link that is down is held without waking it, and the pass goes on to the next chat.

An event that arrives on a mailbox (an accept, an invite answer, a new session, a removal or a leave to pass on) may send
what it calls for on that mailbox's own link while the link is up: member lists, invite answers, leaves, removals, and the
control frames that waited for that session. It never dials and writes on no other mailbox. If the link has gone down, what is
owed waits for the next time it is up. `sync` items are not part of this: they keep rules 1 and 3.

The mailbox that caused the work travels with it (`MailboxReach`): whatever a frame, a session or a link coming up leads to
may write that mailbox only, and dials and wakes none. A frame of the main socket writes no mailbox. A pass over an outbox
keeps to the rules above instead, and the making of a new mailbox, such as one a linked device asks for, brings it up. A
resend that is put off is not sent by a timer: it waits for the mailbox's next link-up.

A chat deleted for everyone loses its route with its rows, so the routes are read before the rows go. The `chat-delete`
for the other devices is sent as part of the delete, and its queued row keeps the two mailboxes, which are never sent, until
it goes. A closed mailbox is not told to the mediator to close while such a row waits on it. A linking action that a frame
of one mailbox led to writes that link pair only, and dials nothing.

A leave the app died in is finished when the group's mailbox link is next up.

Chats moving to mailboxes are sent again one mailbox at a time, minutes apart, and never as the answer to a frame. The
linked devices of a contact hear of a move in such a turn too, so chats that are answered together are not written together.

Items that belong to no chat (settings, contacts, device lists, tokens) go on the link pair. A link pair that is a mailbox
is written when its own link authenticates, behind a frame that arrived on it or a note to self sent on it, or by a
linking action the person started (linking, unlinking, signing out, deleting the account, a request to the main device and
its answer). A removed device is told to leave when its own pair authenticates.

### The price

A mute, a block, a pin, an archive, a nickname or a read mark reaches the other device when that chat next sends or its link
next comes up. The sweep connects every mailbox while the app is open: once a
day for one with traffic in the last 14 days, once a week for any other. What the person did and could not send, their own
messages written offline included, waits for the next connection of that chat's link, which the sweep brings first. A message
that failed on a mailbox is retried when that link next authenticates.

Ordinary messages and calls are not held: what the person sends dials that chat's link at once.

## One act on several chats

A forward to several chats, a delete of several chats that tells the other side or leaves a group, and a round of group
invites (from this device or asked for by a linked one) take the chats one by one, 2 to 30 s apart. The wait is in memory:
if the app is closed or locked during it, the chats not yet reached are not sent to, or not deleted.

## What an act that could not go does

A mailbox that holds something the person did since its last authentication is due at once: a deleted chat, a leave, a
removal, an invite or its answer, a roster, a delete, edit, reaction, pin, timer or verification frame, a message still
not sent, or the `chat-delete` owed to another device. The sweep takes those first, at random, still one mailbox at a time
and 30 to 90 s apart. One that did not come up is not put first again for 10 minutes. Nothing else dials for them. A link
pair is never put first for what it holds: it keeps its ordinary turn, since a report of a new mailbox waits there.

## Copies queued for other devices

A queued copy of a message goes with the message: deleted, expired, cleared, or a view once that was used up. An edit
rewrites the text of the queued copies of its message. A copy, and the state of a chat that no longer exists, is dropped
after 30 days.
