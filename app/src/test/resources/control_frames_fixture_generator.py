#!/usr/bin/env python3
"""Reference generator for control_frames_fixture.json (docs/protocols/whistles.md, "Messages, receipts and the ratchet").

Independent of the Kotlin codecs: the digests, tags, proofs and digit groups come from hashlib and
hmac alone, and every frame case states the verdict a receiver must reach. Android and iOS read the
same JSON; run `python3 control_frames_fixture_generator.py > control_frames_fixture.json` to rebuild it.
"""
import base64
import hashlib
import hmac
import json


def b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


def fp(did: str) -> bytes:
    return hashlib.sha256(b"NyxContact/v1" + b"\x00" + did.encode()).digest()


def ordered(a: bytes, b: bytes):
    return (a, b) if a <= b else (b, a)


def pair_fp(a: str, b: str) -> bytes:
    lo, hi = ordered(fp(a), fp(b))
    return hashlib.sha256(lo + hi).digest()


def digits_of(f: bytes) -> str:
    out = ""
    for off in range(0, 30, 5):
        out += "%05d" % (int.from_bytes(f[off:off + 5], "big") % 100000)
    return out


def digits(a: str, b: str) -> str:
    lo, hi = ordered(fp(a), fp(b))
    return digits_of(lo) + digits_of(hi)


def tag(nonce: str, pf: bytes) -> bytes:
    return hmac.new(nonce.encode(), b"nyx-known/v1" + pf, hashlib.sha256).digest()[:8]


def proof(nonce: str, pf: bytes, scan_did: str) -> bytes:
    return hmac.new(nonce.encode(), b"nyx-confirm/v1" + pf + scan_did.encode(), hashlib.sha256).digest()


def jpeg_header(width: int, height: int) -> bytes:
    """The same hand-built baseline JPEG header as the Android tests' TestJpeg: SOI, JFIF, one DQT, SOF0, SOS, EOI."""
    def segment(marker: int, payload: bytes) -> bytes:
        return bytes([0xFF, marker]) + (len(payload) + 2).to_bytes(2, "big") + payload

    return (
        b"\xff\xd8"
        + segment(0xE0, b"JFIF" + bytes([0, 1, 1, 0, 0, 1, 0, 1, 0, 0]))
        + segment(0xDB, bytes([0]) + bytes([1] * 64))
        + segment(0xC0, bytes([8]) + height.to_bytes(2, "big") + width.to_bytes(2, "big") + bytes([1, 1, 0x11, 0]))
        + segment(0xDA, bytes([1, 1, 0, 0, 0x3F, 0]))
        + bytes([0x12, 0x34, 0xFF, 0xD9])
    )


DID_A = "did:peer:2.Ez6LSAliceKeyAgreement.Vz6MkAliceSigning"
DID_B = "did:peer:2.Ez6LSBobKeyAgreement.Vz6MkBobSigning"
DID_C = "did:peer:2.Ez6LSCarolKeyAgreement.Vz6MkCarolSigning"
SCAN_DID = "did:peer:2.Ez6LSScanFreshKeyAgreement.Vz6MkScanFreshSigning"
OTHER_SCAN_DID = "did:peer:2.Ez6LSOtherScanKeyAgreement.Vz6MkOtherScanSigning"
NONCE = "d2f1c0b7-5a3e-4c1d-9e8f-0a1b2c3d4e5f"

TYPES = {
    "chat-timer": "https://didcomm.org/navia/1.0/chat-timer",
    "reaction": "https://didcomm.org/navia/1.0/reaction",
    "pin": "https://didcomm.org/navia/1.0/pin",
    "message-edit": "https://didcomm.org/navia/1.0/message-edit",
    "message-delete": "https://didcomm.org/navia/1.0/message-delete",
    "contact-confirm": "https://didcomm.org/navia/1.0/contact-confirm",
}

pf_ab = pair_fp(DID_A, DID_B)
pf_ac = pair_fp(DID_A, DID_C)

fixture = {
    "spec": "nyx-android whistles-protocol.md section 3, control frames",
    "generator": "nyx-android app/src/test/resources/control_frames_fixture_generator.py",
    "notes": [
        "fingerprints: fp, pair_fp, digits and link_payload are fixed by the DIDs alone; digits and pair_fp do not depend on the order of the two DIDs, link_payload does.",
        "verification: known_tag for one nonce and one pair, confirm_proof for the same nonce, pair and the scanner's fresh DID for that scan (scan_did); a receiver tests only the pairs it is in and the scans it holds.",
        "known: an INVITE body's known array; parses to the listed tag count, or to nothing when valid is false.",
        "frames: each body is a frame body as the ratchet inner message carries it. valid says whether a receiver reads it; expect is what it reads.",
        "message-delete: expect.ids is what a receiver reads, in order. An entry that is not a string or breaks the message id rule is skipped, the rest are capped at 100 and only then de-duplicated; a frame with nothing left is dropped.",
        "reaction emoji: valid and invalid code point strings of the table in whistles-protocol.md. With at most 12 code points the 48-byte bound cannot be broken alone (a code point is at most 4 bytes), so the bounds are pinned by 12 code points at 48 bytes (valid) and 13 of 3 bytes (invalid).",
        "message_timer: the timer member of a chat body or an attachment descriptor. expect is what a receiver reads (secs clamped), null when the whole timer is absent; the message is stored either way.",
        "invite_timer: the timer member of a group-invite body: the message reading, and absent when rev is over 2147483648.",
        "view_once: an attachment descriptor body as the ratchet inner message carries it, in the thread kind named. valid says whether the descriptor is read at all (otherwise it is dropped whole); view_once is the flag read, thumb_kept whether the item's thumbnail survives.",
        "shown: an INVITE-ACCEPT body; expect is whether the code is read as never exported. Only the boolean true counts.",
        "seen: an INVITE or contact-probe body; expect is whether the scanner read the code with its camera. Only the boolean true counts.",
        "probe_result: a contact-probe-result body; valid says whether it is read, and the nonce and match (unpadded base64url of exactly 8 bytes) are what it reads. A tag of another length, a padded or non-canonical tag, or a member of another type is not read.",
    ],
    "fingerprints": [
        {
            "did_a": DID_A,
            "did_b": DID_B,
            "fp_a": fp(DID_A).hex(),
            "fp_b": fp(DID_B).hex(),
            "pair_fp": pf_ab.hex(),
            "digits": digits(DID_A, DID_B),
            "link_payload_a_b": b64(b"\x01" + fp(DID_A) + fp(DID_B)),
            "link_payload_b_a": b64(b"\x01" + fp(DID_B) + fp(DID_A)),
        }
    ],
    "verification": {
        "nonce": NONCE,
        "did_a": DID_A,
        "did_b": DID_B,
        "known_tag": b64(tag(NONCE, pf_ab)),
        "scan_did": SCAN_DID,
        "other_scan_did": OTHER_SCAN_DID,
        "confirm_proof": b64(proof(NONCE, pf_ab, SCAN_DID)),
        "other_pair_known_tag": b64(tag(NONCE, pf_ac)),
        "other_pair_confirm_proof": b64(proof(NONCE, pf_ac, SCAN_DID)),
        "other_scan_did_confirm_proof": b64(proof(NONCE, pf_ab, OTHER_SCAN_DID)),
    },
    "known": [
        {"name": "32 tags", "valid": True, "count": 32, "tags": [b64(bytes([i]) * 8) for i in range(32)]},
        {"name": "31 tags is not a multiple of 32", "valid": False, "tags": [b64(bytes([i]) * 8) for i in range(31)]},
        {"name": "a tag of 7 bytes", "valid": False, "tags": [b64(bytes([i]) * 8) for i in range(31)] + [b64(b"\x01" * 7)]},
        {"name": "an empty array", "valid": False, "tags": []},
        {"name": "544 tags is over the cap of 512", "valid": False, "tags": [b64(bytes([i % 256]) * 8) for i in range(544)]},
    ],
    "emoji": {
        "valid": [
            "\U0001F44D", "❤️", "1️⃣", "\U0001F468‍\U0001F469‍\U0001F467", "\U0001F3F3️‍\U0001F308",
            "1\u20e3", "#\ufe0f\u20e3", "*\ufe0f\u20e3", "*\u20e3", "0\u20e3",
            # the flag of England: a black flag and a tag sequence
            "\U0001F3F4\U000E0067\U000E0062\U000E0065\U000E006E\U000E0067\U000E007F",
            # at the limits: 12 code points of 4 bytes (48 bytes), 12 of 3 bytes
            "\U0001F44D" * 12,
            "\u2764" * 12,
        ],
        "invalid": [
            "a", "ab", "hello", "1", "#", "*", "1\ufe0f", "a\u20e3", "\U0001F44D1", "\u00a9", "\u00a9\ufe0f",
            "https://example.org", "\U0001F44D text",
            # 13 code points of 4 bytes: over both bounds
            "\U0001F44D" * 13,
            # 13 code points of 3 bytes (39 bytes): over the code point bound alone
            "\u2764" * 13,
        ],
    },
    "message_timer": [],
    "invite_timer": [],
    "view_once": [],
    "shown": [],
    "seen": [],
    "probe_result": [],
    "frames": [],
}

frames = fixture["frames"]


def frame(name, typ, body, valid, expect=None):
    entry = {"name": name, "type": TYPES[typ], "body": body, "valid": valid}
    if expect is not None:
        entry["expect"] = expect
    frames.append(entry)


frame("chat-timer one day", "chat-timer", {"secs": 86400, "rev": 3}, True, {"secs": 86400, "rev": 3})
frame("chat-timer off", "chat-timer", {"secs": 0, "rev": 4}, True, {"secs": 0, "rev": 4})
frame("chat-timer minimum", "chat-timer", {"secs": 30, "rev": 1}, True, {"secs": 30, "rev": 1})
frame("chat-timer maximum", "chat-timer", {"secs": 2419200, "rev": 1}, True, {"secs": 2419200, "rev": 1})
frame("chat-timer below the minimum", "chat-timer", {"secs": 29, "rev": 1}, False)
frame("chat-timer above the maximum", "chat-timer", {"secs": 2419201, "rev": 1}, False)
frame("chat-timer rev zero", "chat-timer", {"secs": 60, "rev": 0}, False)
frame("chat-timer secs a string", "chat-timer", {"secs": "60", "rev": 1}, False)
frame("chat-timer secs a fraction", "chat-timer", {"secs": 60.5, "rev": 1}, False)
frame("chat-timer missing rev", "chat-timer", {"secs": 60}, False)
frame("chat-timer rev past Int.MAX_VALUE", "chat-timer", {"secs": 60, "rev": 2147483648}, True, {"secs": 60, "rev": 2147483648})
frame("chat-timer rev at the ceiling 2^53 - 1", "chat-timer", {"secs": 60, "rev": 2**53 - 1}, True, {"secs": 60, "rev": 2**53 - 1})
frame("chat-timer rev over the ceiling", "chat-timer", {"secs": 60, "rev": 2**53}, False)
frame("chat-timer rev a fraction", "chat-timer", {"secs": 60, "rev": 1.5}, False)
frame("chat-timer rev negative", "chat-timer", {"secs": 60, "rev": -1}, False)

TARGET = "msg-0001"
frame("reaction add", "reaction", {"id": TARGET, "from": DID_A, "emoji": "\U0001F44D", "at": 5}, True,
      {"id": TARGET, "from": DID_A, "emoji": "\U0001F44D", "at": 5})
frame("reaction removal by an absent emoji", "reaction", {"id": TARGET, "from": DID_A, "at": 6}, True,
      {"id": TARGET, "from": DID_A, "emoji": None, "at": 6})
frame("reaction removal by an empty emoji", "reaction", {"id": TARGET, "from": DID_A, "emoji": "", "at": 7}, True,
      {"id": TARGET, "from": DID_A, "emoji": None, "at": 7})
frame("reaction with text", "reaction", {"id": TARGET, "from": DID_A, "emoji": "ok", "at": 5}, False)
frame("reaction at zero", "reaction", {"id": TARGET, "from": DID_A, "emoji": "\U0001F44D", "at": 0}, False)
frame("reaction with a blank from", "reaction", {"id": TARGET, "from": " ", "emoji": "\U0001F44D", "at": 5}, False)
frame("reaction id with a space", "reaction", {"id": "a b", "from": DID_A, "emoji": "\U0001F44D", "at": 5}, False)
frame("reaction emoji not a string", "reaction", {"id": TARGET, "from": DID_A, "emoji": 5, "at": 5}, False)

frame("pin until a time", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": 1800000000000, "at": 5}, True,
      {"id": TARGET, "from": DID_A, "pin": True, "until": 1800000000000, "at": 5})
frame("pin forever", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": 0, "at": 6}, True,
      {"id": TARGET, "from": DID_A, "pin": True, "until": 0, "at": 6})
frame("unpin without until", "pin", {"id": TARGET, "from": DID_A, "pin": False, "at": 7}, True,
      {"id": TARGET, "from": DID_A, "pin": False, "until": 0, "at": 7})
frame("unpin ignores an until", "pin", {"id": TARGET, "from": DID_A, "pin": False, "until": "soon", "at": 8}, True,
      {"id": TARGET, "from": DID_A, "pin": False, "until": 0, "at": 8})
frame("pin ignores extra fields", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": 0, "at": 9, "colour": "red"}, True,
      {"id": TARGET, "from": DID_A, "pin": True, "until": 0, "at": 9})
frame("pin that is not a bool", "pin", {"id": TARGET, "from": DID_A, "pin": "true", "until": 0, "at": 5}, False)
frame("pin missing", "pin", {"id": TARGET, "from": DID_A, "until": 0, "at": 5}, False)
frame("pin without until", "pin", {"id": TARGET, "from": DID_A, "pin": True, "at": 5}, False)
frame("pin until negative", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": -1, "at": 5}, False)
frame("pin until a fraction", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": 1.5, "at": 5}, False)
frame("pin until a string", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": "0", "at": 5}, False)
frame("pin at zero", "pin", {"id": TARGET, "from": DID_A, "pin": True, "until": 0, "at": 0}, False)
frame("pin with a blank from", "pin", {"id": TARGET, "from": " ", "pin": True, "until": 0, "at": 5}, False)
frame("pin id with a space", "pin", {"id": "a b", "from": DID_A, "pin": True, "until": 0, "at": 5}, False)

frame("message-edit text", "message-edit", {"id": TARGET, "at": 2, "text": "edited"}, True,
      {"id": TARGET, "at": 2, "text": "edited"})
frame("message-edit at zero", "message-edit", {"id": TARGET, "at": 0, "text": "edited"}, False)
frame("message-edit with no text", "message-edit", {"id": TARGET, "at": 2}, False)
frame("message-edit with an empty text", "message-edit", {"id": TARGET, "at": 2, "text": ""}, False)
frame("message-edit with a NUL", "message-edit", {"id": TARGET, "at": 2, "text": "a\u0000b"}, False)
frame("message-edit with a bad id", "message-edit", {"id": "", "at": 2, "text": "edited"}, False)

MSG_IDS = ["msg-%04d" % i for i in range(1, 102)]
frame("message-delete one id", "message-delete", {"ids": [TARGET]}, True, {"ids": [TARGET]})
frame("message-delete two ids", "message-delete", {"ids": ["msg-0001", "msg-0002"]}, True, {"ids": ["msg-0001", "msg-0002"]})
frame("message-delete an id of 128 characters", "message-delete", {"ids": ["x" * 128]}, True, {"ids": ["x" * 128]})
frame("message-delete 100 ids", "message-delete", {"ids": MSG_IDS[:100]}, True, {"ids": MSG_IDS[:100]})
frame("message-delete 101 ids reads the first 100", "message-delete", {"ids": MSG_IDS}, True, {"ids": MSG_IDS[:100]})
frame("message-delete duplicates collapse", "message-delete", {"ids": ["msg-0001", "msg-0001", "msg-0002"]}, True, {"ids": ["msg-0001", "msg-0002"]})
frame("message-delete the cap is taken before duplicates collapse", "message-delete", {"ids": ["msg-0001"] * 100 + ["msg-0002"]}, True, {"ids": ["msg-0001"]})
frame("message-delete an invalid id is skipped", "message-delete", {"ids": [TARGET, "a b", ""]}, True, {"ids": [TARGET]})
frame("message-delete invalid ids do not count against the cap", "message-delete", {"ids": ["a b"] * 5 + MSG_IDS[:100]}, True, {"ids": MSG_IDS[:100]})
frame("message-delete a number is skipped", "message-delete", {"ids": [5, TARGET]}, True, {"ids": [TARGET]})
frame("message-delete with no ids", "message-delete", {}, False)
frame("message-delete with an empty array", "message-delete", {"ids": []}, False)
frame("message-delete ids not an array", "message-delete", {"ids": TARGET}, False)
frame("message-delete only invalid ids", "message-delete", {"ids": ["a b", "x" * 129]}, False)

frame("contact-confirm proof", "contact-confirm", {"proof": b64(proof(NONCE, pf_ab, SCAN_DID))}, True,
      {"proof": b64(proof(NONCE, pf_ab, SCAN_DID))})
frame("contact-confirm proof of 31 bytes", "contact-confirm", {"proof": b64(proof(NONCE, pf_ab, SCAN_DID)[:31])}, False)
frame("contact-confirm padded proof", "contact-confirm", {"proof": b64(proof(NONCE, pf_ab, SCAN_DID)) + "="}, False)
frame("contact-confirm with no proof", "contact-confirm", {}, False)



def timer_case(target, name, member, expect):
    target.append({"name": name, "member": member, "expect": expect})


timers = fixture["message_timer"]
timer_case(timers, "one day", {"secs": 86400, "rev": 3}, {"secs": 86400, "rev": 3})
timer_case(timers, "off", {"secs": 0, "rev": 1}, {"secs": 0, "rev": 1})
timer_case(timers, "a negative value reads as off", {"secs": -5, "rev": 1}, {"secs": 0, "rev": 1})
timer_case(timers, "1 reads as 30", {"secs": 1, "rev": 1}, {"secs": 30, "rev": 1})
timer_case(timers, "29 reads as 30", {"secs": 29, "rev": 1}, {"secs": 30, "rev": 1})
timer_case(timers, "30 is kept", {"secs": 30, "rev": 1}, {"secs": 30, "rev": 1})
timer_case(timers, "the maximum is kept", {"secs": 2419200, "rev": 1}, {"secs": 2419200, "rev": 1})
timer_case(timers, "above the maximum reads as the maximum", {"secs": 2419201, "rev": 1}, {"secs": 2419200, "rev": 1})
timer_case(timers, "a huge value reads as the maximum", {"secs": 2**62, "rev": 1}, {"secs": 2419200, "rev": 1})
timer_case(timers, "rev past Int.MAX_VALUE", {"secs": 60, "rev": 2147483648}, {"secs": 60, "rev": 2147483648})
timer_case(timers, "rev at the ceiling", {"secs": 60, "rev": 2**53 - 1}, {"secs": 60, "rev": 2**53 - 1})
timer_case(timers, "rev over the ceiling makes the timer absent", {"secs": 60, "rev": 2**53}, None)
timer_case(timers, "rev zero makes the timer absent", {"secs": 60, "rev": 0}, None)
timer_case(timers, "rev negative makes the timer absent", {"secs": 60, "rev": -1}, None)
timer_case(timers, "rev a fraction makes the timer absent", {"secs": 60, "rev": 1.5}, None)
timer_case(timers, "rev a string makes the timer absent", {"secs": 60, "rev": "1"}, None)
timer_case(timers, "rev missing makes the timer absent", {"secs": 60}, None)
timer_case(timers, "secs a fraction makes the timer absent", {"secs": 60.5, "rev": 1}, None)
timer_case(timers, "secs a string makes the timer absent", {"secs": "60", "rev": 1}, None)
timer_case(timers, "secs a boolean makes the timer absent", {"secs": True, "rev": 1}, None)
timer_case(timers, "secs missing makes the timer absent", {"rev": 1}, None)
timer_case(timers, "a member that is not an object is absent", "60", None)

invites = fixture["invite_timer"]
timer_case(invites, "a seed of 1", {"secs": 3600, "rev": 1}, {"secs": 3600, "rev": 1})
timer_case(invites, "a seed at 2^31", {"secs": 3600, "rev": 2147483648}, {"secs": 3600, "rev": 2147483648})
timer_case(invites, "a seed past 2^31 is absent", {"secs": 3600, "rev": 2147483649}, None)
timer_case(invites, "a seed at the ceiling is absent", {"secs": 3600, "rev": 2**53 - 1}, None)
timer_case(invites, "secs is clamped as a message's is", {"secs": 5, "rev": 2}, {"secs": 30, "rev": 2})

BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
KEY = "IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc"
DIGEST = "0EzqLI0KSMAXuh09IQHD1nDfY5H7837mUxm8pQ0jLzc"


def media_item(kind, **members):
    item = {
        "kind": kind, "media_type": "image/jpeg", "blob": BLOB, "alg": "nyx-blob-1", "key": KEY,
        "digest": DIGEST, "size": 482113, "padded_size": 483328,
    }
    item.update(members)
    return item


IMAGE = media_item("image", width=1920, height=1440, thumb=b64(jpeg_header(128, 96)))
VIDEO = media_item("video", media_type="video/mp4", size=9000000, padded_size=9175040, width=1280, height=720, duration_ms=95000)
FILE = media_item("file", media_type="application/pdf", filename="Q3 report.pdf", size=30000, padded_size=30720)
VOICE = media_item("voice", media_type="audio/mp4", size=29600, padded_size=30720, duration_ms=7400, waveform=b64(bytes(range(64))))


def view_once(name, body, valid, thread="chat", flag=None, thumb_kept=None):
    entry = {"name": name, "thread": thread, "body": body, "valid": valid}
    if valid:
        entry["view_once"] = flag
        entry["thumb_kept"] = thumb_kept
    fixture["view_once"].append(entry)


view_once("a view-once image keeps no thumbnail", {"v": 1, "items": [IMAGE], "view_once": True}, True, flag=True, thumb_kept=False)
view_once("a view-once video", {"v": 1, "items": [VIDEO], "view_once": True}, True, flag=True, thumb_kept=False)
view_once("view_once false is a normal message and keeps its thumbnail", {"v": 1, "items": [IMAGE], "view_once": False}, True, flag=False, thumb_kept=True)
view_once("no view_once member is a normal message", {"v": 1, "items": [IMAGE]}, True, flag=False, thumb_kept=True)
view_once("two items", {"v": 1, "items": [IMAGE, IMAGE], "view_once": True}, False)
view_once("a caption", {"v": 1, "text": "caption", "items": [IMAGE], "view_once": True}, False)
view_once("a file", {"v": 1, "items": [FILE], "view_once": True}, False)
view_once("a voice note", {"v": 1, "items": [VOICE], "view_once": True}, False)
view_once("a number is not a boolean", {"v": 1, "items": [IMAGE], "view_once": 1}, False)
view_once("a string is not a boolean", {"v": 1, "items": [IMAGE], "view_once": "true"}, False)
view_once("true in a whistle thread", {"v": 1, "items": [IMAGE], "view_once": True}, False, thread="whistle")
view_once("false in a whistle thread is a normal message", {"v": 1, "items": [IMAGE], "view_once": False}, True, thread="whistle", flag=False, thumb_kept=True)

for name, body, expect in [
    ("true", {"shown": True}, True),
    ("false", {"shown": False}, False),
    ("a string", {"shown": "true"}, False),
    ("a number", {"shown": 1}, False),
    ("null", {"shown": None}, False),
    ("absent", {}, False),
]:
    fixture["shown"].append({"name": name, "body": body, "expect": expect})

for name, body, expect in [
    ("true", {"seen": True}, True),
    ("false", {"seen": False}, False),
    ("a string", {"seen": "true"}, False),
    ("a number", {"seen": 1}, False),
    ("null", {"seen": None}, False),
    ("absent", {}, False),
]:
    fixture["seen"].append({"name": name, "body": body, "expect": expect})

MATCH = b64(tag(NONCE, pf_ab))
for name, body, valid in [
    ("a matched tag", {"nonce": NONCE, "match": MATCH}, True),
    ("random bytes in place of a tag", {"nonce": NONCE, "match": b64(bytes(range(8)))}, True),
    ("a tag of 7 bytes", {"nonce": NONCE, "match": b64(bytes(7))}, False),
    ("a tag of 9 bytes", {"nonce": NONCE, "match": b64(bytes(9))}, False),
    ("a padded tag is not canonical", {"nonce": NONCE, "match": MATCH + "="}, False),
    ("a tag with the standard alphabet", {"nonce": NONCE, "match": "+/+/+/+/+/+"}, False),
    ("a tag that is not a string", {"nonce": NONCE, "match": 7}, False),
    ("no match member", {"nonce": NONCE}, False),
    ("no nonce", {"match": MATCH}, False),
    ("a blank nonce", {"nonce": " ", "match": MATCH}, False),
    ("a nonce that is not a string", {"nonce": 1, "match": MATCH}, False),
]:
    entry = {"name": name, "body": body, "valid": valid}
    if valid:
        entry["expect"] = {"nonce": body["nonce"], "match": body["match"]}
    fixture["probe_result"].append(entry)

print(json.dumps(fixture, indent=2, ensure_ascii=True))
