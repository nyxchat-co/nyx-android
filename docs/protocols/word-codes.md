# One-time word codes

> The wire format is specified in section 6.3 Word codes of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

A word code is a QR invite that can be read aloud. The owner shows eight words (or 18 letters) beside the QR code; the other person types them in and sends a contact request. Reference vectors: `app/src/fixtures/word_code_fixture.json`, produced by `word_code_fixture_generator.py` with an independent Argon2id, AES-GCM and HMAC implementation.

## Code

Eight BIP-39 words or 18 Crockford base32 letters carry 88 bits: an 80-bit commitment to the invite and 8 bits of check.
The derivation, the payload and the encrypted blob are in the specification section above; the commitment is checked
before any field of the payload is used. A code invite never calls prekey-put or prekey-get.

## Mediator slot (`slot/1`)

Frames `slot-put`, `slot-take` and `slot-drop`, as in specification section 5.7. A slot lives 24 hours; once it is taken, the same claim gets the blob again for ten minutes, any other claim gets NACK `gone`.

Fixtures: `app/src/test/resources/slot/`, shared with the mediator implementation.

## Request

The requester parses the code, takes the slot, opens the blob, mints a receive DID, advertises it, and sends an INVITE (no probe, no `known`) with the requester's profile display name and an optional note of up to 140 code points. The owner sees a pending request with the note as plain text.

An INVITE the mediator refuses for payment leaves a code that is already used up. The requester keeps the taken invite and its receive DID in memory for up to 24 hours, over the sheet's closing and a lock, and sends the INVITE when the same words are entered again.

A code's pending record (`kind=code`, `expiresAt`, `slotId`, `requestedBy`, `requestNote`, `declined`) lives in the Navia secure store; there is no Room change. The owner can answer a request until `expiresAt` + 7 days. The first requester wins; a probe, a declined code and a second requester are dropped silently, and a decline sends nothing. Refreshing the codes screen revokes the old code (drops its slot, withdraws its DID).
