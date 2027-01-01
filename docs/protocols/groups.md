# Groups

> The wire format is specified in section 8. Groups of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

A group has no shared key and no server-side state. Each member makes a DID of their own for the group (a
group DID), and every message to the group is sent as one separate pairwise message from that DID to every other
member's group DID, under one message id. Each pair of group DIDs has its own ratchet session. Adding or
removing a member therefore needs no re-keying: sessions with a removed member's DID are deleted and the app
stops sending to it. The mediator and the gateways never read group types; content is encrypted and routed by
the recipient DID.

A group holds at most 100 members (`AppConstants.Group.MAX_MEMBERS`): an invite past that is not sent, an accept
past it is not linked, and a roster entry past it is not added.

Types are under `https://didcomm.org/navia/1.0/`. Every frame below requires an authenticated sender; a frame
without one is ACKed and dropped before any lookup. Handlers are idempotent under the inbound journal's replay.

## Creating and joining

Alice has a direct chat with Bob and with Carol. To make a group she creates a group DID `AG1`, registers it with
the mediator (AUTH and its ACK must complete before any invite is sent, or replies would arrive at a DID the
mediator cannot route) and sends each invitee a `group-invite` over the existing direct chat.

**`group-invite`** body: `group_id`, `did` (the inviter's group DID), `nonce`, `group_name`, `inviter_name`,
`invitee` (the pairwise DID the invite is addressed to, so a forwarded invite cannot be redirected), `rk` (the
inviter group DID's ratchet bundle: `ik`, `otk`, `kem`, `caps`), optionally `admin_did` (the admin's group
DID) and the group's disappearing-message timer. The receiver accepts an invite only from a proven DID it already
has a direct chat with, compares `invitee` with its own DID when the device is already a member of the group (`invitee` and `admin_did` are optional), and prefers the name it already knows for
the inviter over `inviter_name`. An invite whose `did` is the sender's pairwise DID, or is already in use on this
device, is dropped.

**`group-invite-accept`**, from the invitee's new group DID `BG1`: `group_id`, the invite's `nonce`, `name`
(the name the invitee shares with the group, possibly empty) and `invitee` (their DID from the chat the invite
arrived on). `BG1` starts its outbound ratchet session to `AG1` from `rk`, and the accept is that session's first
(pre-key) message. The inviter counts the accept only when `nonce` and `group_id` match a pending invite and
the sender is authenticated; the nonce shows only that the author saw the invite, so `invitee` binds the invite to
a member only when it equals the DID the invite was sent to.

**`group-members`**, the roster, body `group_id` and `members: [{name, did, admin?}]`. After an accept the inviter
sends the roster to everyone it knows, which is how members learn of each other. A roster is applied only when
the receiver has its own member record for `group_id`, `from` is a known member other than itself, and `from` is
authenticated. The list is add-only: it adds unknown members and lets the sender rename itself, never removes or
overwrites anyone, and a blank name never replaces a known one. At most 256 entries are applied. When a roster
adds a member, the one of the pair with the smaller group DID sends `navia-ratchet/1.0/init`; an `init` from a DID
the roster does not yet name is held in memory for up to 10 minutes.

Routing is by `from` alone, so a group DID belongs to exactly one group on a device. A DID is refused when it is
a member record of another group (including our own), a participant of any other conversation, or the mediator's
DID. A copy for a member without a session waits as `AWAITING_SESSION` and goes out when the session exists.

An invite to a group we already belong to (two members invite the same person) is recorded as accepted at once, no
new DID is made, and the device answers the second inviter with an accept from its existing group DID.

## Messages

A group text or attachment descriptor is routed on receipt by the proven `from`: first as a direct conversation,
otherwise as the member record with that group DID. A DID that matches our own record or several groups finds no
group and is dropped. Edits, reactions, pins and deletes (`message-delete`, only by the author) fan out the same
way. An attachment descriptor goes to every member; the blob is uploaded once and every
member fetches it themselves ([attachments](attachments.md)). Delivery in a group is `DELIVERED` once the first member confirms; each member's own
receipt moves their copy.

A message goes only to the members it was written for: never to one who joined after it was written, unless an
invite of ours that was out by then brought them in, however late the send, a replay or a Retry comes. A message
written while the group has nobody to take it and such an invite is unanswered stays `SENDING` until that invitee
joins.

## Leaving and removal

**`group-leave`**, from a group DID to every member it knows: `group_id`, optionally `"erase": true` (the
receiver first erases that member's messages in the group), and on the admin's leave `admin`, the group DID of who takes
over ([below](#handing-the-group-over)). Accepted when the sender is authenticated, we have our
own record for the group, and the sender is a known member that is not us. The receiver marks the member as left;
the row stays as a tombstone, so the DID never becomes valid again, and a stale roster cannot bring the member
back.

The leaver's conversation becomes `CLOSED` (sending off, history kept, still in the list), its member records are
deleted, its unanswered invites are cancelled, and the group DID's keys are removed from the Navia store once
nothing is owed from it (after a 60 s grace for the closing advertise). Deleting an active group leaves it first; the
admin who does so on the main device hands the group on as a leave does ([below](#handing-the-group-over)).
Inviting someone back after a leave makes a new group DID in the same conversation and brings it back to `ACTIVE`.

**`group-remove`**: `group_id`, `did`, and `"left": true` when the admin passes on that a member left (below). Only the
admin can remove a member. The admin is the group DID our own row holds in `admin_did`: at first the creator (carried by
invites and marked `admin` in a roster, filled once while unknown), afterwards whoever the admin who left named. The
receiver accepts a removal when the sender is authenticated, is that admin and has not left or been removed, and `did` is
another member or ourselves. A removal of another member behaves like a leave with the reason `REMOVED`, or `LEFT`
with `left`; an app that does not know `left` shows such a member as removed. A removal
naming us closes the group like a leave and shows "You were removed from this group". One taken as it arrives (the
relay's receive time within 10 s of our clock, either way) is answered with a `group-leave` to every current member but
the admin who removed us, so that a member whose app does not take the removal learns that we are gone; these leave
together after a wait of up to 30 s, so the answer does not follow the removal at once. One taken later owes it only to
the members who joined through our invites. The admin sends the removed member's copy of a removal after everybody
else's. A removal that passes the other checks is held while we know no admin, or when a current
member who is not the admin sent it, as its sender may be the next admin and the leave that says so has not come. Up to
64 are held per member-sender and 16 from everyone else, per group, for at most 30 days, and applied when a roster or a
leave makes their sender the admin, or shows that the group went through them on its way to the admin.

**A refused accept.** An accept the inviter refuses, because the group is full or because the admin removed the
contact, is answered to the accepter's group DID alone (and their linked devices), once, and the inviter's own
group does not change. An accept that matches no pending invite gets nothing. Taking the accepter in by a later
invite drops an answer that has not gone yet. The admin answers with a `group-remove` naming that DID, which
closes the group there, on the first release too. Anybody else answers with `group-refused`.

**`group-refused`**, from the inviter's group DID to the accepter alone: `group_id`. It is sealed and sent as a
`group-leave` is, from the same outbox, and has its size. The receiver closes the group, as on a removal, when the
sender is authenticated and is who invited them, the invite named somebody else as the admin, the device holds no
row for that admin, and the other current members are exactly the sender: no roster came. Otherwise, for a group
it does not know and for one already closed, the frame does nothing. A `group-leave` never closes a group on its
receiver. The first release does not know `group-refused` and drops it without telling anybody: it keeps the group,
and a later invite to it is answered from the DID it already has.

A group closed by `group-refused` shows "You were removed from this group" and is recorded as `NOT_TAKEN_IN`: unlike
a removal, it lets any member invite that person again, and it hides no earlier removal. The admin's
`group-remove` is a removal like any other, so after it only the admin may invite them back. The first release
shows a restored `NOT_TAKEN_IN` as a leave.

**Who a leave names.** The `to` of a `group-leave` lists more than its recipient only when all of them were members
when the sender's membership ended. A leave that answers an accept that arrives after that end, and every
`group-refused`, names its recipient alone, so that somebody who never was a member learns no other DID. A sender's
own leave or removal drops any refusal still queued from a DID it ends.

## Handing the group over

The admin who leaves chooses the next one. The choice rides in the admin's own `group-leave` as `admin`, and there is no
frame for it: a leave shows a line anyway, and every app in use drops a member of the body it does not know.

```json
{"type":"https://didcomm.org/navia/1.0/group-leave","from":"<A>","to":["<B>","<C>"],"body":{"group_id":"<uuid>","erase":true,"admin":"<B>"}}
```

**Who can take over.** A member whose app knows the handover says so without being asked. Every ratchet frame from a
group DID to the DID it records as the admin carries `"adm": true` in its inner message, and no other frame does. The
admin records it on that member's row. So `admin_did` means two things: on our own row, who the admin is; on
another member's row, whom that member last called the admin. Only the own row is read for who administers the group. The
leave sheet lists the members with the mark, the longest standing one picked, and says that others are not listed. A
member who has sent nothing since updating is not listed yet. With nobody to list, the leave names nobody. Deleting the
chat of an administered group asks the same. Deleting several chats at once asks nobody: each such group goes to the
member who would have been picked, and the dialog says so.

**Taking it.** `admin` counts only from the leaver's own phone: not in a copy from a linked device of theirs (`via`), and
the copy a person's own devices get of a leave carries none. The receiver stores the name on the leaver's tombstone, or
the leaver's own DID where their phone named nobody; the first of these stays, and is taken for 30 days after the leaver
was first shown as gone. A name longer than a DID may be is not taken. Then it walks from the admin its own row records along the names on the tombstones of members who left,
and stops at a member who is here, at a tombstone that names nobody, and at a name that is no member or one who was
removed. It walks after every leave and every roster, so the order in which leaves and the roster that names the admin
arrive does not matter; it also walks again when a member's DID or our own moves, as a name may be the new one, and on
every sweep. On a new admin the
chat shows "X is now the admin", the revisions of the group's name and picture start again (not on the new admin's own
devices, which tell later joiners from them), and removals held from each admin the walk went through are applied. An admin who left and named nobody leaves the group
without one: nobody can remove members or rename it. The member sheet says so and offers a new group with the same
members, which is an ordinary new group with one's own contacts among them picked.

**Sending it.** The leave rows and the name are written in one transaction, and the next admin is told first. The name is
kept on the queued rows, so a retry carries it, and beside the item that tells our other devices, never sent with it, so a
leave that was cut off is finished with it. Only the person's own leave on the main device names anybody. A linked
device of an admin cannot leave, or delete, an administered group with other members: it says to do it on the main
device. A member who can no longer take over by the time the leave is written is not named, and the leave goes on. When a
linked device carries out a leave its main device made, it holds its own frames of it for 10 minutes, so that the leave
that names the next admin reaches the members first. Where the linked device's leave of the admin arrives first all the
same, the receiver keeps its session with the admin until the admin's own leave has been taken, or for 30 days, and that
leave hands the group on although the admin is already shown as gone.

**At an account delete.** On the main device below Maximum, once the mediator is reached and before the account is
closed there, each administered group with a member who can take over is left naming the longest standing one, with
nobody asked. The delete screen lists the groups and who gets each, hidden chats not among them. Nobody else is told of
the delete. A group with nobody to take over, one on a mailbox or on its way to or from one, and every group at Maximum stay as they are;
this is looked at again right before each leave and before each frame of an earlier one is sent. The delete
gives the leaves and their frames 10 seconds and goes on whatever happens, with no further group left after that. A delete
that fails leaves the handed groups handed over: the screen says so, the next try waits for their frames too, and
`account-close` names the group DIDs we left from while their keys are here. "Erase this phone only", the duress PIN and the presence check
send nothing.

**What the new admin sends.** What the person does: a removal, a new name or picture, invites. What an admin sends by
itself, the removals repeated to a new or a returning member, goes only to members with the mark, as an app without the
handover shows it as an empty "New message". A member's first mark brings them the removals made in the group, as they may
have joined through somebody who had not applied them. An admin was handed the group when it did not create it; what
another member's leave says does not make it so. Before a removal, such an admin is told on the main device when a member
without the mark may still see the person and write to them.

## Reliability

`group_roster_outbox`, `group_invite_answer_outbox`, `group_leave_outbox` and `group_remove_outbox` hold a frame
before it is sent and drop it only when the socket has taken it. The same write that changes membership writes the
outbox row, so a frame cannot be lost between the two. On reconnect the rosters go first, then messages, each
group oldest first, with up to 5 automatic attempts per group per process. A roster is rebuilt from the current
members with a new id at each resend. Frames from a group DID that arrive before the group is known are buffered
(200 per group, 50 per sender, 4 MiB, 7 days).

A restored device has its groups and none of their sessions: it sends `init` with reason `restored` to every member
and each member resends what it had not received.

## Between a person's own devices

A removal or a leave is made on one device and owed to the others in the same transaction, as the frame a member
gets. Each device carries it out as its own: it changes its rows and tells the members it knows, who ignore the
second copy. Linked devices have a pair with the main one only, so the main device passes on what it carried out,
with the id and time it came with; a linked device passes nothing on.

- The same holds for the rest of what a linked device does. The `sent`, `read`, `conv` and `local-delete` items the main
  device took from one, its `picture` items and the name in its `settings` item, are queued for the other linked devices
  with the ids and revisions they came with. An item it refused, or one that changed nothing there, is not; nor are the words of a ring.
  Nothing is sent in answer to the frame that brought it: the items leave as anything else owed does, and at Maximum
  those of a chat only as any item of that chat. The level a linked device hears comes from the main device alone.
  Where the link pair is still bound as a mailbox, what was passed on does not leave behind a frame that arrived on it.
  A delete of a chat the main device has is queued before it is carried out. No item of a whistle thread is queued for
  any device.

- An invite names the root's group DID, and only the main device can open an answer to it. A linked device therefore
  asks the main one to send the invite (`ask`, op `invite-group`, `{group_id, members, at}`). The main device answers `stale` when `at` is
  more than 10 minutes from its own clock, either way, and one on an older app answers `unsupported`; the person is
  told to set the clocks or to update. It invites only whom its own picker lists: a chat that is hidden there, or not
  active yet, is answered like a contact it does not have.
- An ask that makes something (`take-code`, `create-group`, `invite-group`, `accept-group`) runs once. A frame that runs again brings its asks with it, so the main device keeps the ids of the last 64 asks it served, with how each ended, while its process runs: for one it has had it sends that again, naming nothing (no linked device reads a chat or group id from an answer), or nothing where the first run is still under way. `show-code` and `history` run again, so no code and no transfer secret is kept, and `announce` runs again, as it makes nothing.
- While the main device is at Maximum a linked device asks it for nothing under a root: `invite-group`, `create-group`,
  `accept-group`, `take-code` or `show-code`. The request would go on the link pair and what the main device does with it
  on a mailbox right after, and the mediator could tie the account's devices to that chat. A linked device goes by the
  level of the main one, not by its own, which does not come down by itself: it keeps what the main device's `settings`
  item says, a lowering too, ordered by the item's `rev`, and apart from it the level the person raised the linked
  device itself to, with the `rev` of the item that carried it. The level is the told one when its `rev` is the higher,
  else the higher of the two. A raise the main device tells is taken over even under a `rev` below one made here, unless
  a newer level of the main device is held. Neither is in a backup, and both are forgotten when a replaced main device is
  confirmed. At Maximum it then refuses before it sends anything and says to do it on the main device. Until it has a
  level it sends the ask, and the main device decides: at Maximum it answers `main-only` before it does any work. A main
  device whose level cannot be read counts as at Maximum. `history` stays: the transfer is on the local network and
  registers nothing with the mediator.
- The main device queues a `settings` item with its level for a device it links, beside the snapshot; after a linked
  device's `settings` item that carries a level, applied or not, one with the level in force; and as a session opens,
  one when the level it last told is missing or another. Nothing answers these. A main device on an older app does none
  of this: a linked device then goes by its own raise until the main device changes its level. A level it could not read
  at start counts as Maximum and is not told by itself, neither as an answer nor as a session opens.
- Only a change the person makes takes the clock as its `rev`, or one more than the `rev` held where that is higher. A
  level the main device sends by itself, in the three cases above, takes one more than the `rev` it holds, without the
  clock, and holds that from then on: a change a linked device made meanwhile and the main device has not had yet stays
  the newer one. A held one more than 366 days past its clock counts for nothing, and the clock is taken then. Where the
  main device takes a name from a linked device, a `settings` item still queued gets that name.
- Every `settings` item a main device queues for a linked one carries `holds_unmoved: true`: at Maximum it keeps the report of
  a linked device for a chat it has not moved to a mailbox yet, and takes it once it has (`mailboxes.md`). A linked device
  that has read it once keeps that, whatever the item's `rev`, and offers to ask for a chat only then. The member is absent
  from a linked device's items and from an app that does not keep reports; any value but `true` counts as absent.
  A device linked earlier reads it from the item the main device queues for it once more (`queueSettingsAgain`), which goes
  even where there is neither a name nor a level to tell again, under `rev` 0 where none was ever told. An app that does not
  know the member reads past it, and such an item changes nothing there but the `rev` it holds.
- A `settings` item that carries a `name` carries `name_rev` too, the profile revision of that name, which an app before
  1.0.3 does not send. The device that takes the name does all of a local rename but the frames to contacts, which the
  device that renamed owes: the account's name and `name_rev`, its own member row and participant entry in every group,
  so a member list it sends later holds the new name. A name with a `name_rev` is ordered by that alone, not by the
  item's `rev`: one below the `name_rev` held, or more than 366 days past the receiver's clock, is not taken and not
  passed on, and the item's level is read all the same. A name with no `name_rev` is ordered by the item's `rev`, and the
  held `name_rev` stays. A name with a `name_rev` that the main device passes on goes under a `rev` no later than its own
  clock, and a level of its own that waits beside it keeps the level's `rev`. Beside a name without one, the later of the
  two revs counts, the passed-on one no later than the main device's clock.
- A level that cannot be taken over, or not stored, leaves its item unapplied: the rest of the frame is applied and the
  frame runs again, a bounded number of times. As a session opens a linked device takes over its main device's level
  when that is higher than its own. A level told under a `rev` more than 366 days past the receiver's clock is refused.
  The main device also keeps a linked device's raise that it could not take over or store, and tries it again as a
  session opens. A level that is only a guess, or a raise that was never written, holds none of it. It is let go once it
  holds, before a change the person makes on the main device is carried out, and with the last linked device.
- The level is `standard`, `maximum`, or for the middle one `tor` as Android and the desktop app send it and `medium` as
  the iOS app does; each app keeps the name it sends and reads both, and refuses any other. A link code says `medium`.
- A linked device's `accept-group` carries `{group_id, group, inviter}`: `group_id` is the invite's row id on the asking
  device, which is all 1.0 sends and reads, and `group` with `inviter` (the inviter's group DID) name the invite on the
  main device, since one that came after linking has a row id of its own there. The main device accepts its own invite of
  that group and member, a waiting one before the newest; with none, and already a member, it answers done.
- An invite the person took on the main device is done on the linked one too: when the `contact` item files the group,
  the invites to it that still wait there become accepted.
- The main device sends the others its member list once a member got it, and they add the members it names under the
  rules above. A list from a linked device is dropped: it decides who may write in the group.
- A new name or picture of a group we administer goes to the others behind the first member's copy; the higher revision wins.
- A removal naming a member this device never met leaves a tombstone, so no later roster adds them; at most 100 in a
  group, and none for a DID in use here.
- At Maximum the items of a group travel on the group's own mailbox, which closes with a leave. The other devices are
  told first, for up to 5 seconds; what has not gone by then is dropped. An app that died in between finishes the leave
  when the group's mailbox link is next up.
- An item of linking (a request, an answer, a device list) sends nothing that waits for a chat's mailbox at Maximum.
  What may leave on which mailbox, and when, is in [mailboxes.md](mailboxes.md).
- A revision stamped from a clock (a chat's mute, pin, archive, block and nickname, the level and name, a name or picture
  from a `profile` or `group-info` frame) is taken only when it is at most 366 days past the receiver's clock. A stored one
  beyond that counts as none, so the next change replaces it.
- A `sent` or `recv` item waiting for another device goes when its message or its chat is deleted here or has expired, and
  after 30 days. One that asks for a delete or says we left stays until it is taken.
- A `conv` item also carries `share_avatar` and `unread`, which an app before 1.0.3 does not send; absent means no change.
  `share_avatar: false` goes when the person switched their picture off for that contact. A receiver switches it off
  whatever came since the item's `rev`, unless that `rev` is more than 366 days past its clock, and never on, whatever the
  value, so it is switched on on each device by itself, and it sends the contact nothing for it.
  `unread` goes when the person marked the chat unread by hand or took the mark off.
- A `picture` item is `{conv?, rev, jpeg?}`. Without `conv` it is the account's own profile picture, with `conv` the one
  the person chose for the contact of that direct chat; `jpeg` (base64, at most 32,768 bytes) absent removes it. The
  receiver decodes it and encodes it again before it stores or passes it on, and refuses the item when that fails or
  when it is no JPEG, over the size, or of a chat that is not direct. It is ordered by its `rev`, apart for the account's
  picture and for each chat, refused more than 366 days past the receiver's clock, and owes the contacts nothing. One
  saved or removed on the receiver while it decodes the item stays, and goes out above the item's `rev`. The
  device that made the change sends it with the picture's profile revision or a higher one. A newly linked device gets
  both kinds of picture with the link snapshot. One with `conv` is an item of its chat, and it goes with its chat: at
  Maximum it waits for a frame of that chat, or for the chat's mailbox link to come up, and leaves on that mailbox. A
  repeated pairing that folds one chat into another reports the kept chat's `conv` state, and its picture when one moved,
  to the other devices.
- The rest of what was passed on from a linked device goes the same way, with its chat, and every passed-on item goes
  after 30 days, one that asks for a delete included. At most 2000 of them wait for a device, the oldest dropped first. A
  `sent` message passed on goes also once its disappearing timer ran out, counted from when it was queued.
- A `sent` item also carries `sent_at`, unix milliseconds, which an app before 1.0.3 does not send: when the message left
  the device, the moment its own timer started there, and not when it was written. It is a member of the item, not of the
  inner message, and it is passed on unchanged.
- A copy of the person's own disappearing message, of a direct chat or a group, is filed with its timer running from
  `sent_at`, or from the receiver's clock where that is earlier, and one whose time is up is not filed. Without
  `sent_at`, or with one that is no positive number, the timer runs from when the copy is filed: it may stay a little
  longer, and is never lost.
- A group that was left and joined again goes to the others as a new `contact` item. They take it when we joined later
  than in the membership they hold, whether or not the leave has reached them, so a late item of the old membership
  brings nothing back.
- A direct chat that still waits for the other person's answer goes to a computer too, and again once it is active; the second item
  turns the waiting chat active and keeps the pin and the mute it has there. A linked phone hears of it only once it is active, since
  1.0 leaves a chat it holds as it is. The same second item heals a chat that a snapshot brought while it waited.
- A chat made while the snapshot of a new device is read follows the snapshot, never goes ahead of it: a snapshot is filed only on
  a device that has no chat. A device that still waits for its snapshot files no `contact` item, which 1.0 can send too early.
  The items of the chats wait for the snapshot and those `contact` items, and leave behind them in their order.
- A `contact` item changes a chat the receiver has (a waiting one turned active, a group joined again) only when the main device
  sent it. The main device makes every pairing and joins every group, for a linked device too.
- A chat that ends on the main device while it waits, or is folded into another chat of the contact, takes its queued `contact`
  item with it, and a computer that was told of it gets a `chat-delete`. A folded chat with messages stays on the computer.
- The main device relays a `profile` and a `group-info` frame as it relays a message: to a device the sender does not know.

- A removal counts from a linked device only while that device is in the signed list of our DID in the group, as the
  members check it.
- A leave counts from any device that is still linked. A device linked a moment ago is not in the group's list yet, and
  a check would lose its leave and keep the account in the group. So a stolen linked device can make the main one leave
  any group, and ask the members to delete what we wrote there. In a group that lists it, it can send the members both
  by itself; unlinking ends it, the history stays here, and a new invite brings the account back.
- A leave made before this device joined is ignored: it waited while the account left, was invited again and accepted,
  and is of the membership that is over.

## A member who was away

The mediator keeps a frame for 30 days, so a member away for longer has lost the rosters, leaves and removals of
the meantime. The members notice when it is back: the first frame a session opens (a message, a receipt or an
`init`) after 29 days without one is the sign. In the transaction that takes that frame, a main device that knows of
a change the member may have missed queues for it (`GroupCatchUp`):

- the roster, when somebody joined or moved to a new DID, from the admin and from about ten of the other members,
  drawn at random;
- from the admin alone, a `group-remove` for each member removed and, with `left`, for each who left. A member who
  moved and is gone since is named by the DID it moved from, which is the one the returning member knows. An admin who
  was handed the group sends these only to a member with the mark ([above](#handing-the-group-over)).

A member who only reads sends nothing, its receipts included, because a receipt travels behind a message of its own.
Its silence therefore looks the same as an absence, and nothing on the other devices tells the two apart: receipts
wait in memory only, so a missing one proves nothing, and one for a single message says nothing about the days
around it. The cost is bounded instead. A change counts as missed only when it is

- later than the member's last message in the group, or, when that is no longer stored, than 31 days before its last
  frame: the 30 days that frame may have waited, and one more;
- later than its joining, so nobody is told of a DID that was given up before their time;
- older than 23 days. A later one still waits for the member at the mediator, also when this device heard of it up to
  a week late.

So a member is told of a change once, and a leave in a group of 100 where everybody writes once in five weeks costs
at most one frame to each. The frames go out at one random moment 30 s to 3 min later, so a member who writes to a
hundred others is not answered by all of them at once. They are sent again only if the mediator did not take them,
and dropped when the recipient is no longer a member by then. The mediator sees frames between two members, as it
does for the receipts they send each other.

A roster must not reach a removed member, so a device that may have missed a removal itself gives none: one that
joined before its own last absence of 29 days or its own restore. Older versions kept no note of an absence, so a
device that updates counts as away until 29 days before the update, and in a group older than that only the admin
answers. The admin is exempt, except on a restored device. A device that does not know who
the admin is stays silent, and so does a linked device: the main one answers for the account. Nobody answers for a
silence that was the device's own absence.

The receiver takes these frames as any other roster and removal. It honours `left` only within 31 days after an
absence of its own; at any other time the member is shown as removed, so an admin cannot pass a removal off as a
leave.

## Known gaps

- What a member missed while away reaches it only from members whose app does the above. Removals and leaves need
  the admin: when the group has none, or the admin is away or is the one who is back, the returning member keeps showing and
  writing to members who are gone. A member who moved to a new DID meanwhile appears as a new member beside the old
  one. Changes of the group's name and picture are not sent again.

- First write wins: a malicious member of group A can register a DID in A before another group learns it and so
  redirect that DID's traffic into A. Closing this needs a `group_id` in group message frames.
- Three cases leave a member with the old admin, who is gone, so the new one is not taken there: the admin's device was
  destroyed while the leave was going out; the member was away for more than 30 days; the member's app did not know the
  handover when the admin left, and reads "This group has no admin" once updated. Only the admin who left could prove the
  choice to them.
- An admin who was handed the group is exempt from the rule that a device which may have missed a removal gives no
  roster, although it did not make the removals before its own.
- A leave the app finishes after it died at Maximum names no next admin.
- Telling every member after a removal of us needs our clock within 10 s of the relay's: a device whose clock is further
  off tells only the members it invited.
- A linked device that was taken from its owner can still make the account leave a group until it is unlinked
  ([above](#between-a-persons-own-devices)).
- A restored device has the marks its backup held: a member who updated since then is not listed until they write again.
- A member without the mark may show an empty "New message" when the new admin renames the group or changes its picture.
- A leave made offline at Maximum stays on the device it was made on: the person leaves the group on the others by hand.
- An invite sent for a linked device is not marked as sent there, and a new name or picture given before anyone joined
  stays on its device until somebody does.
- An invite a linked device on the first release sent itself cannot be repaired by inviting again: an invitee who took it
  answers a second invite from the session they have. They have to leave and be invited anew, or be listed by another member.
- Nothing repairs an item that was lost on the way to another device.
- A member the leaver never met gets no `group-leave` and keeps sending; the leaver's device drops those frames.
