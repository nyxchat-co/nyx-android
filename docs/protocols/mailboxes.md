# Mailboxes at Maximum

At Maximum each chat has a DID and a link of its own, a mailbox, so that the mediator cannot tell that the chats belong to
one person. The link pair to a device of the account is a mailbox too when it was made at Maximum. Below Maximum nothing in
this document applies.

A device linked below Maximum has no such pair and gets one only by being linked again. The main device asks the person
before a move to Maximum, or once if it is at Maximum already, and unlinks such a device on a yes and the PIN, only while
Maximum is in force and stored. No chat moves until the person has answered, or while such an unlink is still to be done.
With no yes the device stays, and Linked devices says so. The sheet that asks comes up unasked, so it takes no tap in its
first second in front; only its buttons answer it, and one closed any other way asks again at the next open. The list of a
move from a root that is no mailbox to a mailbox names no linked device, so a device that stayed has no DID in a chat once it
has moved.

At Maximum the main device tells a device whose link pair is no mailbox nothing of a root that is a mailbox: no `contact`
item, ring token or list of that chat goes to it, and a DID it reports under such a root is not filed. A pair not known to be
a mailbox counts as none.

A removal at Maximum writes the link pair of the removed device alone, at once. The lists the other devices of the account get
are queued and leave behind a user frame or at a connect.

## Nothing on two mailboxes at once

No single event writes on, or dials, the mailboxes of several chats. A connection of the main socket, a frame in another
chat and a session that arrives elsewhere say nothing about a chat, so none of them sends what that chat owes.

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
hit take no turn while Tor is down, a dial of theirs that does not come up is given up, and links that waited for Tor, a
whistle thread's too, take gaps of 2 to 30 s after it in one line, each beginning when the one before has ended. A link whose
chat is on screen or that a call holds does not wait. A dial that is given up leaves what the link owes, such as a send of
the person's. A request or a send that the background cut off asks for no dial at the return, when the main account connects:
what it was for waits for the link's next authentication.

A session that arrives on a mailbox is served whether or not the main socket is connected: an account whose DIDs are all
mailboxes has none.

A send into a link that is down is held without waking it, and the pass goes on to the next chat.

An event that arrives on a mailbox (an accept, an invite answer, a new session, a removal or a leave to pass on) may send
what it calls for on that mailbox's own link while the link is up: member lists, invite answers, leaves, removals, and the
control frames that waited for that session. It never dials and writes on no other mailbox. If the link has gone down, what is
owed waits for the next time it is up. `sync` items are not part of this: they keep rules 1 and 3.

The mailbox that caused the work travels with it (`MailboxReach`): whatever a frame, a session or a link coming up leads to
may write that mailbox only, and dials and wakes none. A frame of the main socket writes no mailbox. The other way round, a
frame of a mailbox sends nothing on the main socket: a link pair that is not a mailbox is heard only behind a frame of its
own. A leave another device made, once heard, is passed on by the same rule, and advertises no mailbox of the group. A pass over an outbox
keeps to the rules above instead, and the making of a new mailbox, such as one a linked device asks for, brings it up. A
resend that is put off is not sent by a timer: it waits for the mailbox's next link-up.

A chat deleted for everyone loses its route with its rows, so the routes are read before the rows go. The `chat-delete`
for the other devices is sent as part of the delete, and its queued row keeps the two DIDs of the chat, which are never
sent, until it goes. A row for a chat that had not moved yet goes as an ordinary message between them; one whose mailbox has
closed since is dropped. A closed mailbox is not told to the mediator to close while such a row waits on it. A linking action that a frame
of one mailbox led to writes that link pair only, and dials nothing.

A leave the app died in is finished when the group's mailbox link is next up.

Which account may be asked to delete the blobs of a chat that goes is also read while the chat's row stands, and a blob is
only ever named to the account that uploaded it: one uploaded before a chat moved, or moved back, and one whose chat is
already gone, is left to expire. A linked device asks no delete from a mailbox, as the blob may be another device's: the
delete counts as done.

Chats moving to mailboxes are sent again one mailbox at a time, minutes apart, and never as the answer to a frame. The
linked devices of a contact hear of a move in such a turn too, so chats that are answered together are not written together.
A kept due time that lies further ahead than any gap is long was left by a clock set back, and is drawn again.

Items that belong to no chat (settings, contacts, device lists, tokens) go on the link pair. A link pair that is a mailbox
is written when its own link authenticates, behind a frame that arrived on it or a note to self sent on it, or by a
linking action the person started (linking, unlinking, signing out, deleting the account, a request to the main device and
its answer). A removed device is told to leave when its own pair authenticates. A closing of one of its DIDs that is a
mailbox (`did-close`) goes on that mailbox's own link, and at Maximum never on the main socket. Below Maximum the closing of a
link pair's DID goes on the main socket, as the pair never leaves its mailbox. The sweep takes a mailbox that has one waiting;
a closing whose mailbox of ours is closed is left out. The closing of the device's account DID follows the others, and at
Maximum it goes only where one of them takes the main socket. A `closings` item keeps the rules of a `device-keys` report. The report of a new mailbox (`device-keys`)
is the exception: it leaves only on a link-up of the pair that the sweep itself dialled (until it is days late, see below), never
behind a frame or the mint. A
note to self that goes to several devices writes the first pair at once and each further one after a gap.

A chat made on the main device goes to the linked devices as a `contact` item. Below Maximum it leaves by itself two seconds later.
At Maximum it is only queued then: a frame on the link pair right after a new mailbox, or behind the first message in it, would tie
the account's devices to that chat. It waits for the pair's own turn like every item above, and until it came a message sent in that
chat waits here too.
A chat that ends before the other person answered has no mailbox to a linked device, so the `chat-delete` for it goes on the link
pair, at that pair's turns too.

A linked device at Standard asks its main device for the message history by itself until it has it. With all chats over Tor it neither
asks nor opens a connection on the local network by itself, where the transfer would show that the two devices belong together: a try
starts only when the setup screen that waits for the history comes to the front, or when the person asks for it over the chats. A
device that 1.0 linked never asks: it gets the history by being unlinked and linked again. Each act is good for one try: it waits 20
seconds for the answer, dials only within the two minutes a code lives, time asleep counted, and ends when this device moves to
another network. A raise of the level ends a try that runs.

### The price

A mute, a block, a pin, an archive, a nickname or a read mark reaches the other device when that chat next sends or its link
next comes up. The sweep connects every mailbox while the app is open: once a
day for one with traffic in the last 14 days, once a week for any other. What the person did and could not send, their own
messages written offline included, waits for the next connection of that chat's link, which the sweep brings first. A message
that failed on a mailbox is retried when that link next authenticates.

Ordinary messages and calls are not held: what the person sends dials that chat's link at once.

A wake hit stays stored until its mailbox has authenticated, so a hit taken while Tor is down, or whose dial failed, is
tried again, also after the app was closed.

## One act on several chats

A forward to several chats, a share to several chats, a delete of several chats that tells the other side or leaves
a group, and a round of group invites (from this device or asked for by a linked one) are stored for all the chats first and
then sent one chat at a time:

- a forward and a share store every message and attachment as waiting;
- a delete does its local part, with the rows that have something to tell kept queued;
- invites are kept in `group_invites` as `QUEUED`, shown as waiting, and become `PENDING` just before each is sent.

So an app that closes or locks in between loses nothing: what was not sent is owed, and goes when the chat's link next comes
up, which the sweep brings. Two kinds of delete are done whole at their turn instead, and are not done if the app ends before
it: a whistle thread, and a group that still has changes of ours queued.

The first chat on a mailbox goes at once and each further one 2 to 30 s after the one before it ran, so turns held up by a
suspension do not end together. Chats of the main account go together; when the act has one of them, every mailbox waits a
gap. Scheduled messages that fall due together in several chats are spread the same way, and the alarm is armed for the rest
in case the process ends.

## Attachments

The blobs of a mailbox chat are asked for on that mailbox's link ([attachments.md](attachments.md)). On a linked device the
mailbox is the DID it speaks as under the one the chat names. A mailbox that writes nothing yet is asked nothing, and its
transfers wait as for a link that is down. What was queued under the account's grant before the chat's blobs went this way
is encrypted again under a new key and uploaded by the mailbox. A chat a linked device at Maximum has no working DID in yet
(none, or one that is no mailbox and that the main device's list does not name) has nothing asked of the account: it fetches,
uploads and deletes nothing, and a tap or a send there does not count as one that goes at once. What waits is taken up by
the chat's own mailbox when that authenticates, at a foreground or a PIN once the DID is named, and at once when the level is
lowered. At Maximum the blobs move in turns, one chat at a time:

- what the person just did in one chat goes at once and may dial its link: a send there until it has left, and a tap on an
  item. Nothing else that is queued goes with it;
- everything else waits its turn: a share or a forward to several chats, a scheduled message, what is sent again after a
  reconnect, and what is left after a PIN, a foregrounding, a mailbox that authenticated or a retry;
- a turn starts only for a chat with something ready for the network, a gap of 2 to 30 s after the one before ended. A
  message that waits only for the other side, for the keys of a session or for an invitee, starts none. The turn dials that
  chat's mailbox, waiting at most 90 s, then runs the upload and the tapped downloads to their end, and brings the link up
  again if it closed under them. Preparation uses no network and waits for no turn;
- after a turn that failed, or whose mailbox did not come up, the whole line stands still for a time drawn at random between
  30 and 120 s, doubling with each further failure up to 5 to 10 min, until a turn moves something. The chat of that turn
  comes again after a wait drawn from one that doubles from 30 s to 5 min, or when its mailbox authenticates;
- a mailbox chat's turn also waits while the main account still has attachments to send, up to a time drawn between 5 and
  10 minutes, and then one gap more, so the two halves of one act do not go side by side. An upload of the main account that
  has just ended, and Tor becoming ready, when the main account connects, are each followed by a gap too;
- a connection of the main account starts none of them;
- an automatic download takes no turn and never dials. It starts when its message arrives on the mailbox or when the
  mailbox authenticates, and at no connection of the main account, foregrounding or change of network. It runs on its own
  chat's link while that link is up, one at a time for each chat. While the link stays up, one that was cut goes on when the
  app is back, and one whose tries failed is tried again after a wait drawn from one that doubles from 1 min to 15 min.

What stays: a turn that ended well is followed by the next one 2 to 30 s later, so a mediator can still see that such
accounts tend to follow one another.

Below Maximum a mailbox chat's transfers run at once, as the main account's do.

What is left waits for its mailbox, which the sweep brings: a message still not sent counts as owed, and so does a download
that was started and has not finished, once the mailbox has not authenticated for 5 minutes, unless it waits for an unmetered
network.

A whistle thread's account is taken in turn in the same way, at every level. Its turn may dial its link, since no sweep
would. The deletes of its fetched blobs take turns of the same line: the turn brings the link up and asks once it is
authenticated. An account whose link is up is asked before any turn and waits for no other account's answer, a report of a
fetched item asks its own account alone, and what is being asked ends when the app leaves the foreground.

## What an act that could not go does

A mailbox that holds something of the person's that is still queued is due at once: a deleted chat, a leave, a removal, an
invite or its answer, a roster, a delete, edit, reaction, pin, timer or verification frame, a message still not sent, the
`chat-delete` owed to another device, or the device list of a removal that the person said goes at once. It counts when it was queued after the mailbox last authenticated, or has been queued
for more than 5 minutes. The sweep takes such mailboxes at random, still one mailbox at a time and 30 to 90 s apart, in turns
with the mailboxes that are due by their age. One that did not come up is not put first again for 10 minutes. Nothing else
dials for them. A link pair is never put first for what it holds: it keeps its ordinary turn, since a report of a new mailbox
waits there. Only a report that is long overdue brings its turn forward (see below).

Two parts of linking a device follow from this. A join is complete at Maximum once the account is filed, with no mailbox made;
below Maximum it is complete once a list of the main device names it. And a link the main device's app died in is taken up, and
ended if it cannot finish, when the pair's own link comes up.

## Mailboxes of a linked device

A linked device writes each chat from a DID of its own under the account's DID there, and at Maximum that DID is a mailbox. It
makes one only for a chat made after the link (or a group joined again since), never because something arrived: not at the join
and not when the main device's `contact` item comes. A direct chat that still waited for its acceptance at the link counts as
made after it. Such chats are made one at a time on the schedule of the chat moves, with 30 minutes added to each gap drawn and a wait longer than a day drawn again.
For one that was already due when the session opened, 5 to 40 minutes are drawn once, as time the app still has to be open: it is
counted down across sessions, each taking off at least 3 minutes. No mint follows sooner than 2 to 3 minutes after the session
takes its wait up. The chats the link brought get no mailbox there by themselves, only when the person asks (below), and a
mailbox already made stays. How a device tells the two apart is its own: the reference app keeps a mark beside each chat it was
told of after the link.

A mint and the link pairs are kept apart. A mint that is due waits while a link pair has authenticated in the last 10 to 40
minutes, or has a wake hit pending. While it waits, the app does not dial the link pairs by itself (not by the sweep, not for a
hit), for three sessions at most, and after a mint it leaves them alone for another 10 to 40 minutes. What the person does still
dials them. That last quiet time is set before the mailbox is made.

Once a list of the main device names the new DID, the mailbox stays silent for a further 2 to 8 hours, drawn once and kept across
restarts, for a DID that is a mailbox. After that the sweep owes it a turn, and the first thing leaves on a link-up the sweep
dialled or the one that opening the chat dialled, never on one a wake caused or one dialled again after it closed. A link that is
up by then, a chat held on screen or one not yet idle, is no such link-up: at its turn the sweep closes it and dials anew, though
not during a call on that chat or while a transfer of it runs, which wait for a later turn. Until then nothing at all is sealed
from it, the first frame of a session included.

What passes no seal is held the same way. A call signal carries no ratchet, and the keys of a group call are sealed under the DID
the device sits under. So while the hold lasts the chat does not ring on this device and starts no call here, the account's other
devices ring, and no signal and no key leaves from the new DID. Frames to the mediator alone (its own link's) go as on any
mailbox.

A device whose link pair is no mailbox (it was linked below Maximum) makes no mailbox at Maximum and sends no report there; its
chats stay not set up.

A level lowered below Maximum ends every one of these waits at once.

### The report of a new mailbox

The linked device tells the main device of the DID with `device-keys`. Made at Maximum, or naming a mailbox, a report keeps
these rules whatever the level is when it leaves:

- it has a time of its own, drawn when it is queued: from 3 to 24 hours later;
- one report leaves at a time, picked at random among those that are due, and the next one on that pair waits 6 to 18 hours;
- it goes on a link-up of the pair that the sweep dialled (below Maximum, where the pair is no mailbox, at a connection): never on
  one a wake or the person caused, or on a link dialled again after it closed;
- the sweep dials the pair a day after it last authenticated, as any active mailbox. Once a report has been overdue for 1 to 4
  hours of the app being open (drawn once, counted across sessions, each counting for 10 minutes at least) it dials sooner, though
  not in the first 10 minutes of a session (2 to 3 where that time was used up before the session began);
- a report that is 3 to 5 days (drawn with it) past the time it could go, its own or the end of the gap after the last one, goes on
  the next link-up of the pair, whatever caused it.

A `device-keys` item that keeps these rules is filled with a member `pad` to 32,768 bytes of JSON, so its size does not tell the
size of a group; a receiver reads the members it knows. A group larger than one item holds is still reported in several. A report
under no rules, made and sent below Maximum, is not filled. A report that waits keeps no
sign-out and no level change waiting.

The report of a chat the person asked for (below) keeps the filling and none of the times: it leaves at once, on the pair's own
link, and moves no other report's time or gap.

The session the main device's answer starts on a new mailbox writes nothing by itself: what waits for it leaves when that
mailbox's link next authenticates, or behind a frame the person causes in the chat.

A root that moved since the linked device took it is followed: the main device keeps, locally and until the chat is deleted,
where its roots moved while it has a linked device, files the reported DID under the chat's current root and owes its contacts the
new list without writing any of their mailboxes for it.

At a move from a root that is no mailbox to one that is, every linked device stays behind: the main device sends each the old
root's list signed anew and naming no device. A linked device forgets and closes a DID of its own that a newer list of its root
named before and names no more: the chat is not set up there until it is asked for, which makes a new DID. The lists of a move are
queued by the write that moves, and at Maximum they, and the ring tokens of the move, wait as a report does: for a link-up of
their pair that the sweep dialled, or any link-up once they are 3 to 5 days old. Neither a wake, nor a frame that came on the
pair, nor the person's own linking action sends them.

A `device-keys` item of a DID that is a mailbox says so with the member `mailbox: true`; for any other DID the member is absent,
as from an app before 1.0.3. At Maximum the main device keeps a report that says so when its root is no mailbox yet, and takes it
once the chat has moved or the level is lower; the answer to one taken so waits for the pair's own link too. A report without the
member is not kept: its DID is filed where the root is then, and stays behind at a move.

A linked device at Maximum neither reports nor reuses a DID that is no mailbox, as one it made below Maximum: a report of it that
still waits is dropped with the DID, and asking for the chat drops the DID and makes a mailbox.

### A chat that is not set up

Until the main device's list names this device's DID in the chat, and the new mailbox may write (above), the device writes
nothing in it and says so in place of the composer. It offers nothing there that would have to reach the other side (sending,
reacting, deleting for everyone, pinning, the timer, group changes, calls), and the chat is not a target of a forward or a share.
Deleting it for this device and reading it stay; a group deleted there is not left. A level lowered below Maximum opens every such
chat at once, but one whose DID is a mailbox that no list names yet: its report still has its time to wait, and the chat opens as
soon as a list names the DID.

### A chat the person asks for

At Maximum, on a linked device whose link pair is a mailbox and whose main device says it keeps reports (`holds_unmoved`,
`groups.md`), the person may ask for one chat that does not work there yet. Elsewhere the chat only says that it is not set up. The
app says first what it costs: the DID is made, reported and answered one right after another, so the mediator can tell that the
chats asked for belong to one person, and probably those the device set up by itself. That word comes up at the first opening of
such a chat and from the chat's menu. By itself it comes up once for each chat, and where it could only say that the chat is not set
up, once more at the first opening the offer can be made at.

On a yes the device makes the chat's DID if it has none, reports it unless a list already names it (a report that waits, or one
that has no answer, goes again), and neither the report nor the new mailbox waits: no first hours, and the mailbox is dialled as
soon as a list names the DID. Leaving the chat takes none of that back. It takes an open main device about a minute; after two the
chat asks for the app to be opened on it, which is also what is needed where the main device has yet to move the chat. The main
device does not know the difference.

A mailbox a linked device made for a chat that none of its rows names (an ask or a pass cut off, a DID dropped and not closed) is
closed when the next session opens.

A mailbox that comes up settles its own messages only: those of other chats keep waiting.

## Copies queued for other devices

A queued copy of a message goes with the message: deleted, expired, cleared, or a view once that was used up. An edit
rewrites the text of the queued copies of its message. Both take the copies of the message's own author only: an id is its
sender's choice, so another member may have sent one with the same. A copy, and the state of a chat that no longer exists, is dropped
after 30 days.

A linked device whose DID in a chat is not yet named by our signed list gets the chat's messages from the main device,
also below Maximum and whatever list the sender named. At Maximum they wait for that chat's mailbox, or for a session with
one of our device DIDs on it. The linked device asks its root for that session once the root's list names its DID. For each
device and chat the queue keeps 1,000 copies and 2 MiB. Over the number, the sender with the most copies loses its oldest;
over the size, the sender with the most bytes does; a sender's member lists go after its other copies, and our own sends
count as one sender. What this account asks for itself (a delete, a leave, a removal) is not counted. A delete a peer sent
is capped alone for each sender, one that took a message away going last, and ages out after 30 days. A hidden chat is relayed only for a stale list, and hiding a chat drops the received
copies that wait. A message relayed more than 5 minutes after the main device got it is filed without a notification of its
own: the linked device posts one silent notice, at most once per chat in 5 minutes.
