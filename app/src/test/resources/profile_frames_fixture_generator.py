#!/usr/bin/env python3
"""Reference generator for profile_frames_fixture.json (the `profile` and `group-info` frames).

Independent of the Kotlin codec: every frame case states the verdict a receiver must reach and the
members that survive, and the expected names come from unicodedata alone. A picture is a stand-in:
`FF D8 FF E0` and a SHA-256 stream to the exact length, with the hash of the decoded bytes in
`expect`. Android and iOS read the same JSON byte for byte; rebuild it with
`python3 profile_frames_fixture_generator.py > profile_frames_fixture.json`.
"""
import base64
import hashlib
import json
import unicodedata

PROFILE = "https://didcomm.org/navia/1.0/profile"
GROUP_INFO = "https://didcomm.org/navia/1.0/group-info"
MAX_REV = 2**53 - 1
MAX_NAME_CODE_POINTS = 64
MAX_AVATAR_BYTES = 32768
MAX_AVATAR_BASE64_CHARS = (MAX_AVATAR_BYTES + 2) // 3 * 4
NOW = 1764930000000


def sanitize(raw: str) -> str:
    """Control, format, line and paragraph separators dropped, whitespace collapsed, 64 code points at most."""
    out = []
    pending_space = False
    for ch in raw:
        if len(out) >= MAX_NAME_CODE_POINTS:
            break
        if unicodedata.category(ch) in ("Cc", "Cf", "Zl", "Zp"):
            continue
        if ch.isspace() or unicodedata.category(ch) == "Zs":
            pending_space = bool(out)
            continue
        if pending_space:
            out.append(" ")
            pending_space = False
            if len(out) >= MAX_NAME_CODE_POINTS:
                break
        out.append(ch)
    return "".join(out)


def name(rev, value):
    return {"rev": rev, "value": value}


def jpeg_bytes(size, seed="avatar"):
    out = bytearray(b"\xff\xd8\xff\xe0")
    counter = 0
    while len(out) < size:
        out += hashlib.sha256(f"{seed}:{counter}".encode()).digest()
        counter += 1
    return bytes(out[:size])


def avatar(rev, data):
    return {"rev": rev, "jpeg": base64.b64encode(data).decode()}


def kept_name(register):
    return {"rev": register["rev"], "value": sanitize(register["value"])}


def kept_avatar(register, data):
    return {"rev": register["rev"], "sha256": hashlib.sha256(data).hexdigest() if data is not None else None}


def valid(label, type_, body, group_id=None, avatar_bytes=None):
    """A frame that reads; `avatar_bytes` is the picture it carries, or None for a removal."""
    expect = {}
    if group_id is not None:
        expect["group_id"] = group_id
    if "name" in body:
        expect["name"] = kept_name(body["name"])
    if "avatar" in body:
        expect["avatar"] = kept_avatar(body["avatar"], avatar_bytes)
    return {"name": label, "type": type_, "body": body, "valid": True, "expect": expect}


def partial(label, type_, body, expect_name=None, expect_avatar=None, group_id=None):
    """A frame with one member dropped: `expect_name` or `expect_avatar` is what is left."""
    expect = {}
    if group_id is not None:
        expect["group_id"] = group_id
    if expect_name is not None:
        expect["name"] = kept_name(expect_name)
    if expect_avatar is not None:
        expect["avatar"] = kept_avatar(expect_avatar[0], expect_avatar[1])
    return {"name": label, "type": type_, "body": body, "valid": True, "expect": expect}


def invalid(label, type_, body):
    return {"name": label, "type": type_, "body": body, "valid": False}


long_name = "‮" + "ab" * 30 + "\U0001F600" * 10
pic = jpeg_bytes(900)
max_pic = jpeg_bytes(MAX_AVATAR_BYTES)
over_pic = jpeg_bytes(MAX_AVATAR_BYTES + 1)

frames = [
    valid("profile with a name", PROFILE, {"name": name(NOW, "Ana")}),
    valid("profile at the lowest revision", PROFILE, {"name": name(1, "Ana")}),
    valid("profile at the highest revision", PROFILE, {"name": name(MAX_REV, "Ana")}),
    valid("profile with spaces to collapse", PROFILE, {"name": name(NOW, "  Ana \t Maria  ")}),
    valid("profile cut at 64 code points through a surrogate pair, bidi controls stripped", PROFILE, {"name": name(NOW, long_name)}),
    valid("profile with unknown members", PROFILE, {"name": name(NOW, "Ana"), "extra": 1, "nested": {"a": []}}),
    valid("group-info with a name", GROUP_INFO, {"group_id": "group-0001", "name": name(NOW, "Family")}, "group-0001"),
    valid("group-info with unknown members", GROUP_INFO, {"group_id": "group-0001", "name": name(NOW, "Family"), "extra": True}, "group-0001"),
    valid("profile with a picture", PROFILE, {"avatar": avatar(NOW, pic)}, avatar_bytes=pic),
    valid("profile with a name and a picture", PROFILE, {"name": name(NOW, "Ana"), "avatar": avatar(NOW, pic)}, avatar_bytes=pic),
    valid("profile with a picture of exactly 32768 bytes", PROFILE, {"avatar": avatar(NOW, max_pic)}, avatar_bytes=max_pic),
    valid("profile with a picture at the highest revision", PROFILE, {"avatar": avatar(MAX_REV, pic)}, avatar_bytes=pic),
    valid("profile that removes the picture, jpeg absent", PROFILE, {"avatar": {"rev": NOW}}),
    valid("profile that removes the picture, jpeg null", PROFILE, {"avatar": {"rev": NOW, "jpeg": None}}),
    valid("profile with a name and a removal", PROFILE, {"name": name(NOW, "Ana"), "avatar": {"rev": NOW}}),
    valid("profile with a picture and unknown members", PROFILE, {"avatar": {"rev": NOW, "jpeg": avatar(NOW, pic)["jpeg"], "extra": 1}, "extra": []}, avatar_bytes=pic),
    valid("group-info with a picture", GROUP_INFO, {"group_id": "group-0001", "avatar": avatar(NOW, pic)}, "group-0001", pic),
    valid("group-info with a name and a picture", GROUP_INFO, {"group_id": "group-0001", "name": name(NOW, "Family"), "avatar": avatar(NOW, pic)}, "group-0001", pic),
    valid("group-info that removes the picture", GROUP_INFO, {"group_id": "group-0001", "avatar": {"rev": NOW}}, "group-0001"),
    partial("profile with a picture of 32769 bytes keeps the name", PROFILE, {"name": name(NOW, "Ana"), "avatar": avatar(NOW, over_pic)}, expect_name=name(NOW, "Ana")),
    partial("profile with a picture that is not base64 keeps the name", PROFILE, {"name": name(NOW, "Ana"), "avatar": {"rev": NOW, "jpeg": "not base64 !!"}}, expect_name=name(NOW, "Ana")),
    partial("profile with a picture of the wrong type keeps the name", PROFILE, {"name": name(NOW, "Ana"), "avatar": {"rev": NOW, "jpeg": 5}}, expect_name=name(NOW, "Ana")),
    partial("profile with a picture that is a PNG keeps the name", PROFILE, {"name": name(NOW, "Ana"), "avatar": {"rev": NOW, "jpeg": base64.b64encode(b"\x89PNG\r\n\x1a\n" + bytes(40)).decode()}}, expect_name=name(NOW, "Ana")),
    partial("profile with a picture revision of 0 keeps the name", PROFILE, {"name": name(NOW, "Ana"), "avatar": avatar(0, pic)}, expect_name=name(NOW, "Ana")),
    partial("profile with a blank name keeps the picture", PROFILE, {"name": name(NOW, "  "), "avatar": avatar(NOW, pic)}, expect_avatar=(avatar(NOW, pic), pic)),
    partial("group-info with a bad picture keeps the name", GROUP_INFO, {"group_id": "group-0001", "name": name(NOW, "Family"), "avatar": {"rev": NOW, "jpeg": ""}}, expect_name=name(NOW, "Family"), group_id="group-0001"),
    invalid("profile with neither member", PROFILE, {}),
    invalid("profile whose body is a string", PROFILE, "Ana"),
    invalid("profile whose body is a list", PROFILE, []),
    invalid("profile whose name is a string", PROFILE, {"name": "Ana"}),
    invalid("profile with revision 0", PROFILE, {"name": name(0, "Ana")}),
    invalid("profile with a negative revision", PROFILE, {"name": name(-1, "Ana")}),
    invalid("profile with a fractional revision", PROFILE, {"name": name(1.5, "Ana")}),
    invalid("profile with a revision that is a string", PROFILE, {"name": name("1", "Ana")}),
    invalid("profile with a revision that is a boolean", PROFILE, {"name": name(True, "Ana")}),
    invalid("profile with a revision past 2^53 - 1", PROFILE, {"name": name(MAX_REV + 1, "Ana")}),
    invalid("profile with no revision", PROFILE, {"name": {"value": "Ana"}}),
    invalid("profile with no value", PROFILE, {"name": {"rev": NOW}}),
    invalid("profile with a value that is a number", PROFILE, {"name": name(NOW, 5)}),
    invalid("profile with a value that is null", PROFILE, {"name": name(NOW, None)}),
    invalid("profile with a blank value", PROFILE, {"name": name(NOW, "   ")}),
    invalid("profile with a value of control characters only", PROFILE, {"name": name(NOW, "‮\u0007")}),
    invalid("profile with a picture only and the picture is not base64", PROFILE, {"avatar": {"rev": NOW, "jpeg": "????"}}),
    invalid("profile with a picture only and the picture is empty", PROFILE, {"avatar": {"rev": NOW, "jpeg": ""}}),
    invalid("profile with a picture of 32769 bytes only", PROFILE, {"avatar": avatar(NOW, over_pic)}),
    invalid("profile with a picture of the wrong type only", PROFILE, {"avatar": {"rev": NOW, "jpeg": 5}}),
    invalid("profile with a picture that is not JPEG only", PROFILE, {"avatar": avatar(NOW, b"GIF89a" + bytes(40))}),
    invalid("profile with a picture of 32772 bytes, past the base64 limit", PROFILE, {"avatar": avatar(NOW, jpeg_bytes(MAX_AVATAR_BYTES + 4))}),
    invalid("profile with a removal at revision 0", PROFILE, {"avatar": {"rev": 0}}),
    invalid("profile whose picture is a string", PROFILE, {"avatar": "AAAA"}),
    invalid("profile with a picture and no revision", PROFILE, {"avatar": {"jpeg": avatar(NOW, pic)["jpeg"]}}),
    invalid("profile with a picture revision of 0", PROFILE, {"avatar": avatar(0, pic)}),
    invalid("profile with a negative picture revision", PROFILE, {"avatar": avatar(-1, pic)}),
    invalid("profile with a fractional picture revision", PROFILE, {"avatar": avatar(1.5, pic)}),
    invalid("profile with a picture revision that is a string", PROFILE, {"avatar": avatar("1", pic)}),
    invalid("profile with a picture revision past 2^53 - 1", PROFILE, {"avatar": avatar(MAX_REV + 1, pic)}),
    invalid("group-info with a picture and no group id", GROUP_INFO, {"avatar": avatar(NOW, pic)}),
    invalid("group-info without a group id", GROUP_INFO, {"name": name(NOW, "Family")}),
    invalid("group-info with a blank group id", GROUP_INFO, {"group_id": " ", "name": name(NOW, "Family")}),
    invalid("group-info with a group id that is a number", GROUP_INFO, {"group_id": 7, "name": name(NOW, "Family")}),
    invalid("group-info without a name", GROUP_INFO, {"group_id": "group-0001"}),
    invalid("group-info with a revision of 0", GROUP_INFO, {"group_id": "group-0001", "name": name(0, "Family")}),
]

supersedes = [
    {"name": "higher revision", "stored": 5, "incoming": 6, "applies": True},
    {"name": "equal revision is a replay", "stored": 5, "incoming": 5, "applies": False},
    {"name": "lower revision is stale", "stored": 5, "incoming": 4, "applies": False},
    {"name": "first ever", "stored": 0, "incoming": 1, "applies": True},
]

next_rev = [
    {"name": "clock ahead of the stored revision", "stored": 5, "now_ms": NOW, "expect": NOW},
    {"name": "clock behind the stored revision", "stored": 5, "now_ms": 3, "expect": 6},
    {"name": "first change", "stored": 0, "now_ms": 10, "expect": 10},
    {"name": "stored revision one below the ceiling", "stored": MAX_REV - 1, "now_ms": 3, "expect": MAX_REV},
    {"name": "stored revision at the ceiling refuses", "stored": MAX_REV, "now_ms": 3, "expect": None},
]

print(json.dumps(
    {
        "limits": {
            "max_rev": MAX_REV,
            "max_name_code_points": MAX_NAME_CODE_POINTS,
            "max_avatar_bytes": MAX_AVATAR_BYTES,
            "max_avatar_base64_chars": MAX_AVATAR_BASE64_CHARS,
        },
        "frames": frames,
        "supersedes": supersedes,
        "next_rev": next_rev,
    },
    indent=2,
))
