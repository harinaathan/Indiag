"""Write a test vector for the encrypted file format, made independently of the phone's code.

    python tools/make_envelope_vector.py [--out android/app/src/test/resources/envelope-v1.json]

Needs the 'cryptography' package. The key in the output exists only to make the vector and
protects nothing: never use it for real data. The phone's unit tests must decrypt the vector;
this script checks it decrypts here first. The format is described in docs/05-relay-protocol.md.
"""
import argparse
import base64
import json
import os
import pathlib
import struct
import sys

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAGIC = b"IND1"
OAEP = padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None)


def seal(plain, public_key):
    key, nonce = AESGCM.generate_key(bit_length=256), os.urandom(12)
    wrapped = public_key.encrypt(key, OAEP)
    header = MAGIC + struct.pack(">H", len(wrapped)) + wrapped + nonce
    return header + AESGCM(key).encrypt(nonce, plain, header)


def unseal(sealed, private_key):
    if sealed[:4] != MAGIC:
        raise ValueError("not an Indiag envelope")
    size = struct.unpack(">H", sealed[4:6])[0]
    wrapped, nonce = sealed[6:6 + size], sealed[6 + size:18 + size]
    header = sealed[:18 + size]
    return AESGCM(private_key.decrypt(wrapped, OAEP)).decrypt(nonce, sealed[18 + size:], header)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out", type=pathlib.Path,
                        default=pathlib.Path("android/app/src/test/resources/envelope-v1.json"))
    args = parser.parse_args()

    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    plain = b"Indiag test vector: not a recording.\n" + bytes(range(256)) * 4
    sealed = seal(plain, private.public_key())
    if unseal(sealed, private) != plain:
        sys.exit("the vector does not decrypt")

    b64 = lambda data: base64.b64encode(data).decode()
    vector = {
        "note": "TEST ONLY. This key protects nothing.",
        "private_key_pkcs8": b64(private.private_bytes(
            serialization.Encoding.DER, serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption())),
        "public_key_x509": b64(private.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)),
        "plaintext": b64(plain),
        "sealed": b64(sealed),
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(vector, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {args.out} ({len(sealed)} bytes sealed)")


if __name__ == "__main__":
    main()
