#!/usr/bin/env python3
"""Writes word_code_fixture.json: the one-time word code of docs/protocols/word-codes.md as an independent reference.

Needs `cryptography` 47 or newer (Argon2id). The Argon2 calls are listed in the fixture so the apps' unit
tests, which cannot reach Navia, can answer them from the table; Navia's Argon2id is the same function.
Run from this folder: python3 word_code_fixture_generator.py
"""
import base64
import hashlib
import hmac
import json
import re
from pathlib import Path

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.argon2 import Argon2id

HERE = Path(__file__).resolve().parent
WORDS = (HERE.parent / "main/res/raw/bip39_english.txt").read_text().split()
assert len(WORDS) == 2048
CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
M, T, P = 65536, 3, 1
BLOB_BYTES = 3100
PLAIN_BYTES = 3072

calls = []


def b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def argon(secret: bytes, salt: bytes) -> bytes:
    out = Argon2id(salt=salt, length=32, iterations=T, lanes=P, memory_cost=M).derive(secret)
    calls.append({"secret": secret.hex(), "salt": salt.hex(), "out": out.hex()})
    return out


def check_byte(c: bytes) -> int:
    return hashlib.sha256(b"nyx-code/1 check" + c).digest()[0]


def words_of(c: bytes) -> list:
    bits = int.from_bytes(c + bytes([check_byte(c)]), "big")
    return [WORDS[(bits >> (77 - 11 * i)) & 0x7FF] for i in range(8)]


def letters_of(c: bytes) -> str:
    bits = int.from_bytes(c + bytes([check_byte(c)]), "big") << 2
    text = "".join(CROCKFORD[(bits >> (85 - 5 * i)) & 31] for i in range(18))
    return "-".join(text[i:i + 6] for i in (0, 6, 12))


def payload_of() -> bytes:
    kem = bytes((i * 7 + 3) % 256 for i in range(1184))
    rk = {
        "ik": b64(bytes(range(32))),
        "otk": b64(bytes(range(32, 64))),
        "caps": 3,
        "kh": b64(hashlib.sha256(kem).digest()),
    }
    body = {
        "did": "did:peer:2.Ez6LSfixtureWordCodeDid.Vz6MkfixtureKey.SeyJ0IjoiZG0ifQ",
        "nonce": "00112233445566778899aabbccddeeff",
        "rk": rk,
        "kem": b64(kem),
        "s": b64(bytes(range(100, 116))),
    }
    return json.dumps(body, separators=(",", ":")).encode()


def plain_of(payload: bytes) -> bytes:
    return len(payload).to_bytes(2, "big") + payload + bytes(PLAIN_BYTES - 2 - len(payload))


def seal(payload: bytes, nonce: bytes) -> dict:
    plain = plain_of(payload)
    commit_pass = hashlib.sha256(b"nyx-code/1 commit" + plain).digest()
    c = argon(commit_pass, b"nyx-code/1/commit")[:10]
    prk = argon(c, b"nyx-code/1/locate")
    ident = hmac.new(prk, b"id", hashlib.sha256).digest()[:16]
    key = hmac.new(prk, b"key", hashlib.sha256).digest()
    blob = nonce + AESGCM(key).encrypt(nonce, plain, ident)
    assert len(blob) == BLOB_BYTES
    return {
        "payload": payload.decode(),
        "commit_pass": commit_pass.hex(),
        "c": c.hex(),
        "words": words_of(c),
        "letters": letters_of(c),
        "prk": prk.hex(),
        "id": b64(ident),
        "key": key.hex(),
        "nonce": nonce.hex(),
        "blob": b64(blob),
    }


# The reference reading of typed text; the apps' parsers must agree with it on every case below
def damerau1(a: str, b: str) -> bool:
    if a == b or abs(len(a) - len(b)) > 1:
        return False
    if len(a) == len(b):
        diff = [i for i in range(len(a)) if a[i] != b[i]]
        if len(diff) == 1:
            return True
        return len(diff) == 2 and diff[1] == diff[0] + 1 and a[diff[0]] == b[diff[1]] and a[diff[1]] == b[diff[0]]
    short, long_ = (a, b) if len(a) < len(b) else (b, a)
    return any(long_[:i] + long_[i + 1:] == short for i in range(len(long_)))


def resolve(token: str):
    if token in WORDS:
        return WORDS.index(token)
    if len(token) >= 4:
        hits = [i for i, w in enumerate(WORDS) if w[:4] == token[:4]]
        if len(hits) == 1:
            return hits[0]
    hits = [i for i, w in enumerate(WORDS) if damerau1(token, w)]
    return hits[0] if len(hits) == 1 else None


def code_of(indices: list):
    bits = 0
    for i in indices:
        bits = bits << 11 | i
    raw = bits.to_bytes(11, "big")
    return raw[:10] if raw[10] == check_byte(raw[:10]) else None


def parse(text: str):
    tokens = re.findall(r"[a-z]+", text.lower())
    word_result = None
    if len(tokens) >= 8:
        resolved = [resolve(t) for t in tokens]
        if len(tokens) == 8:
            if None in resolved:
                word_result = ("unknown_word", resolved.index(None) + 1)
            else:
                c = code_of(resolved)
                word_result = ("valid", c.hex()) if c else ("checksum", None)
        else:
            found = set()
            full = False
            for start in range(len(tokens) - 7):
                window = resolved[start:start + 8]
                if None in window:
                    continue
                full = True
                c = code_of(window)
                if c:
                    found.add(c.hex())
            if len(found) == 1:
                word_result = ("valid", found.pop())
            else:
                word_result = ("checksum", None) if full else ("length", None)
    if word_result is not None and word_result[0] == "valid":
        return word_result
    letters = parse_letters(text)
    return letters if letters[0] == "valid" or word_result is None else word_result


def parse_letters(text: str):
    flat = re.sub(r"[^0-9A-Za-z]", "", text).upper().replace("O", "0").replace("I", "1").replace("L", "1")
    if len(flat) != 18 or any(ch not in CROCKFORD for ch in flat):
        return ("length", None)
    bits = 0
    for ch in flat:
        bits = bits << 5 | CROCKFORD.index(ch)
    if bits & 3:
        return ("checksum", None)
    raw = (bits >> 2).to_bytes(11, "big")
    return ("valid", raw[:10].hex()) if raw[10] == check_byte(raw[:10]) else ("checksum", None)


def expect(text: str) -> dict:
    kind, detail = parse(text)
    return {"input": text, "result": kind, "detail": detail}


def main() -> None:
    payload = payload_of()
    sealed = seal(payload, bytes(range(200, 212)))
    c = bytes.fromhex(sealed["c"])
    words = sealed["words"]
    letters = sealed["letters"]
    prefixes = " ".join(w[:4] for w in words)
    typo = list(words)
    typo[2] = typo[2][:-1] + "q"  # one letter wrong
    swapped = list(words)
    swapped[0], swapped[1] = swapped[1], swapped[0]
    unknown = list(words)
    unknown[3] = "zzzzzz"
    bad_pad = letters.replace("-", "")
    last = CROCKFORD.index(bad_pad[-1])
    bad_pad = bad_pad[:-1] + CROCKFORD[last ^ 1]
    first_wrong = list(words)
    first_wrong[0] = "g" + first_wrong[0][1:]  # the first letter wrong, so the prefix cannot find it
    other = bytes(range(1, 11))  # a second code, whose letters hold a 1
    other_letters = letters_of(other)
    assert "1" in other_letters
    cases = [
        " ".join(words),
        " ".join(words).upper(),
        "  " + "   ".join(words) + "\n",
        " ".join(f"{i + 1}. {w}," for i, w in enumerate(words)),
        "my code is " + " ".join(words) + ", thanks for the help",
        prefixes,
        " ".join(typo),
        " ".join(unknown),
        " ".join(swapped),
        " ".join(words[:7]),
        letters,
        letters.lower().replace("-", " "),
        letters.replace("0", "O").replace("1", "I"),
        bad_pad,
        "",
        " ".join(first_wrong),
        other_letters.replace("1", "L"),
        " ".join(words + words_of(other)),
    ]
    fixture = {
        "wordlist_sha256": hashlib.sha256((HERE.parent / "main/res/raw/bip39_english.txt").read_bytes()).hexdigest(),
        "argon2": {"memory_kib": M, "iterations": T, "parallelism": P},
        "seal": sealed,
        "argon2_calls": calls,
        "parse": [expect(text) for text in cases],
        "blob_chars": 4134,
    }
    (HERE / "word_code_fixture.json").write_text(json.dumps(fixture, indent=2) + "\n")
    print("c", c.hex(), " ".join(words), letters)


main()
