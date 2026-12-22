#!/usr/bin/env python3
"""Reference generator for mentions_fixture.json (the `mentions` body field of a group message).

Independent of the Kotlin codec: offsets are computed here, in UTF-16 code units, from the text.
Android and iOS read the same JSON byte for byte; rebuild it with
`python3 mentions_fixture_generator.py > mentions_fixture.json`.
"""
import json

ID = "11111111-2222-3333-4444-555555555555"
MAX_DID_BYTES = 2048


def u16(s):
    return len(s.encode("utf-16-le")) // 2


def at(text, sub, did, nth=0):
    """The entry for the nth occurrence of `sub` (which starts with '@') in `text`."""
    pos = -1
    for _ in range(nth + 1):
        pos = text.index(sub, pos + 1)
    return {"start": u16(text[:pos]), "len": u16(sub), "did": did}


def body(text, *members, reply_to=None):
    obj = {"text": text}
    if reply_to:
        obj["reply_to"] = reply_to
    for key, value in members:
        obj[key] = value
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False)


def entries_body(text, mentions):
    return body(text, ("mentions", mentions))


B, A, C = "did:key:zB", "did:key:zA", "did:key:zC"
REPLY = {"id": ID, "from": A, "kind": "text", "text": "quoted"}

valid_arrays = []


def valid(name, text, mentions):
    valid_arrays.append({"name": name, "text": text, "mentions": mentions, "valid": True})


def invalid(name, text, mentions):
    valid_arrays.append({"name": name, "text": text, "mentions": mentions, "valid": False})


t = "👍 @Bob"
valid("emoji before the mention", t, [at(t, "@Bob", B)])
t = "@Zo🦊 ok"
valid("emoji inside the mention", t, [at(t, "@Zo🦊", B)])
t = "@Zoë hi"
valid("combining mark inside the mention", t, [at(t, "@Zoë", B)])
t = "@Bob́ x"
valid("range ends just before a combining mark", t, [at(t, "@Bob", B)])
t = "שלום @דנה"
valid("hebrew", t, [at(t, "@דנה", B)])
t = "hi @Ann و @سارة ok"
valid("latin and arabic, two mentions", t, [at(t, "@Ann", A), at(t, "@سارة", B)])
t = "@A@B"
valid("adjacent mentions", t, [at(t, "@A", A), at(t, "@B", B)])
t = "@Bob and @Bob"
valid("the same did twice", t, [at(t, "@Bob", B), at(t, "@Bob", B, 1)])
t = "@a " * 20
valid("exactly 20 entries", t, [at(t, "@a", B, n) for n in range(20)])
t = "ping @Bob"
valid("mention at the end of the text", t, [at(t, "@Bob", B)])
t = "*@Bob*"
valid("inside formatting markers", t, [at(t, "@Bob", B)])
t = "@" + "🦊" * 64
valid("longest name, 64 code points", t, [{"start": 0, "len": 129, "did": B}])
t = "hi @Bob"
valid("a did in no roster", t, [at(t, "@Bob", "did:peer:2.Ez6LSnotInAnyRoster")])
valid("empty array", t, [])

t = "hi @Bob"
good = at(t, "@Bob", B)
invalid("21 entries", "@a " * 21, [at("@a " * 21, "@a", B, n) for n in range(21)])
t2 = "@Bo@Bob"
invalid("overlap", t2, [{"start": 0, "len": 4, "did": B}, {"start": 3, "len": 4, "did": B}])
t2 = "@A @B"
invalid("descending order", t2, [at(t2, "@B", B), at(t2, "@A", A)])
invalid("end past the text", t, [{"start": 3, "len": 5, "did": B}])
invalid("start at the length", "hi @", [{"start": 4, "len": 2, "did": B}])
invalid("negative start", t, [{"start": -1, "len": 4, "did": B}])
for n in (0, 1):
    invalid("len %d" % n, t, [{"start": 3, "len": n, "did": B}])
invalid("len 130", "@" + "a" * 130, [{"start": 0, "len": 130, "did": B}])
invalid("no @ at start", t, [{"start": 2, "len": 4, "did": B}])
invalid("end between surrogates", "@🦊", [{"start": 0, "len": 2, "did": B}])
invalid("start as 3.0", t, [{"start": 3.0, "len": 4, "did": B}])
invalid("start as a string", t, [{"start": "3", "len": 4, "did": B}])
invalid("len as a string", t, [{"start": 3, "len": "4", "did": B}])
invalid("start as 1e1", "0123456789@Bob", [{"start": "__1e1__", "len": 4, "did": B}])
invalid("start over int range", t, [{"start": 2147483647 + 2, "len": 4, "did": B}])
invalid("start at Long.MAX_VALUE", t, [{"start": 9223372036854775807, "len": 2, "did": B}])
invalid("start wraps at 32 bits", t, [{"start": 4294967299, "len": 4, "did": B}])
invalid("did missing", t, [{"start": 3, "len": 4}])
invalid("did a number", t, [{"start": 3, "len": 4, "did": 7}])
invalid("did empty", t, [{"start": 3, "len": 4, "did": ""}])
invalid("did without the prefix", t, [{"start": 3, "len": 4, "did": "key:zB"}])
invalid("did over 2048 bytes", t, [{"start": 3, "len": 4, "did": "did:" + "a" * (MAX_DID_BYTES - 3)}])
invalid("did with NUL", t, [{"start": 3, "len": 4, "did": "did:key:z\u0000B"}])
invalid("entry not an object", t, [3])
invalid("array of arrays", t, [[3, 4, B]])

bodies = []
t = "hi @Bob!"
m = [at(t, "@Bob", B)]
bodies.append({"name": "ascii", "body": entries_body(t, m), "group": True, "expect": {"text": t, "mentions": m}})
bodies.append({"name": "with a reply", "body": body(t, ("mentions", m), reply_to=REPLY), "group": True, "expect": {"text": t, "mentions": m}})
bodies.append({"name": "direct thread ignores the array", "body": entries_body(t, m), "group": False, "expect": {"text": t, "mentions": []}})
bodies.append({"name": "invalid array keeps the text", "body": entries_body(t, [{"start": 0, "len": 4, "did": B}]), "group": True, "expect": {"text": t, "mentions": []}})
bodies.append({"name": "empty array alone is an object body", "body": entries_body(t, []), "group": True, "expect": {"text": t, "mentions": []}})
for label, value in (("a string", "x"), ("an object", {}), ("a number", 3), ("null", None)):
    raw = body("hi", ("mentions", value))
    bodies.append({"name": "mentions as %s stays verbatim" % label, "body": raw, "group": True, "expect": {"text": raw, "mentions": []}})

encode = []
encode.append({"name": "one mention", "text": t, "reply_to": None, "mentions": m, "body": entries_body(t, m)})
encode.append({"name": "mention and reply", "text": t, "reply_to": REPLY, "mentions": m, "body": body(t, ("mentions", m), reply_to=REPLY)})
two = "hi @Bob and @Ann"
mm = [at(two, "@Bob", B), at(two, "@Ann", A)]
encode.append({"name": "two mentions", "text": two, "reply_to": None, "mentions": mm, "body": entries_body(two, mm)})
encode.append({"name": "no mentions stays plain", "text": "hello", "reply_to": None, "mentions": [], "body": "hello"})

edits = []
edits.append({"name": "edit with a mention", "body": {"id": ID, "at": 2, "text": t, "mentions": m}, "expect_mentions": m})
edits.append({"name": "edit without the field", "body": {"id": ID, "at": 2, "text": t}, "expect_mentions": []})
edits.append({"name": "edit with a bad range", "body": {"id": ID, "at": 2, "text": t, "mentions": [{"start": 0, "len": 4, "did": B}]}, "expect_mentions": []})
edits.append({"name": "edit with a string", "body": {"id": ID, "at": 2, "text": t, "mentions": "x"}, "expect_mentions": []})
edits.append({"name": "edit with an empty array", "body": {"id": ID, "at": 2, "text": t, "mentions": []}, "expect_mentions": []})

out = json.dumps({"bodies": bodies, "arrays": valid_arrays, "encode": encode, "edits": edits}, indent=2, ensure_ascii=False)
print(out.replace('"__1e1__"', "1e1"))
