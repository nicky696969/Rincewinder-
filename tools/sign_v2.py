#!/usr/bin/env python3
"""Podpis APK schématem v2 (APK Signature Scheme v2) bez Android SDK.

Použití:
  v2sign.py genkey KEYDIR            vytvoří RSA 3072 klíč + certifikát + PKCS12 zálohu
  v2sign.py sign KEYDIR IN.apk OUT.apk
  v2sign.py check IN.apk             kontrola zarovnání nekomprimovaných položek

Specifikace: source.android.com/docs/security/features/apksigning/v2
Podpis: RSASSA-PKCS1-v1_5 + SHA-256 (id 0x0103). Jen v2: minSdk appky je 34.
"""
import hashlib
import os
import secrets
import struct
import sys
import datetime

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.serialization import pkcs12
from cryptography.x509.oid import NameOID

V2_ID = 0x7109871A
ALG_RSA_PKCS1_SHA256 = 0x0103
MAGIC = b"APK Sig Block 42"
CHUNK = 1 << 20


def u32(n):
    return struct.pack("<I", n)


def u64(n):
    return struct.pack("<Q", n)


def lp(b):
    return u32(len(b)) + b


def find_eocd(data):
    # EOCD: min. 22 B, komentář až 65535 B
    lo = max(0, len(data) - 22 - 0xFFFF)
    for i in range(len(data) - 22, lo - 1, -1):
        if data[i:i + 4] == b"PK\x05\x06":
            comment_len = struct.unpack_from("<H", data, i + 20)[0]
            if i + 22 + comment_len == len(data):
                return i
    raise SystemExit("EOCD nenalezen: soubor není ZIP")


def sections(data):
    eocd = find_eocd(data)
    cd_size, cd_off = struct.unpack_from("<II", data, eocd + 12)
    if cd_off + cd_size != eocd:
        raise SystemExit("centrální adresář nekončí u EOCD (ZIP64 nebo poškozený soubor)")
    if data[cd_off - 16:cd_off] == MAGIC:
        raise SystemExit("APK už má podpisový blok; podepisuj nepodepsané APK")
    return cd_off, cd_size, eocd


def digest_sections(parts):
    chunk_digests = []
    for part in parts:
        for i in range(0, len(part), CHUNK):
            c = part[i:i + CHUNK]
            chunk_digests.append(hashlib.sha256(b"\xa5" + u32(len(c)) + c).digest())
    return hashlib.sha256(b"\x5a" + u32(len(chunk_digests)) + b"".join(chunk_digests)).digest()


def load_key(keydir):
    with open(os.path.join(keydir, "key.pem"), "rb") as f:
        key = serialization.load_pem_private_key(f.read(), password=None)
    with open(os.path.join(keydir, "cert.der"), "rb") as f:
        cert_der = f.read()
    return key, cert_der


def sign(keydir, src, dst):
    key, cert_der = load_key(keydir)
    data = open(src, "rb").read()
    cd_off, cd_size, eocd = sections(data)
    a = data[:cd_off]
    c = data[cd_off:eocd]
    d = bytearray(data[eocd:])
    # V digestu pole „offset centrálního adresáře“ = začátek podpisového bloku = původní cd_off
    struct.pack_into("<I", d, 16, cd_off)
    digest = digest_sections([a, c, bytes(d)])

    digests = lp(lp(u32(ALG_RSA_PKCS1_SHA256) + lp(digest)))
    certs = lp(lp(cert_der))
    attrs = lp(b"")
    signed_data = digests + certs + attrs
    sig = key.sign(signed_data, padding.PKCS1v15(), hashes.SHA256())
    signatures = lp(lp(u32(ALG_RSA_PKCS1_SHA256) + lp(sig)))
    pub = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    signer = lp(signed_data) + signatures + lp(pub)
    v2_value = lp(lp(signer))

    pair = u64(4 + len(v2_value)) + u32(V2_ID) + v2_value
    block_size = len(pair) + 8 + 16
    block = u64(block_size) + pair + u64(block_size) + MAGIC

    d2 = bytearray(data[eocd:])
    struct.pack_into("<I", d2, 16, cd_off + len(block))
    with open(dst, "wb") as f:
        f.write(a + block + c + bytes(d2))
    return hashlib.sha256(cert_der).hexdigest()


def verify(path):
    """Nezávislé ověření vlastního výstupu: rozparsuje blok, přepočítá digest a podpis."""
    data = open(path, "rb").read()
    eocd = find_eocd(data)
    cd_size, cd_off = struct.unpack_from("<II", data, eocd + 12)
    if data[cd_off - 16:cd_off] != MAGIC:
        raise SystemExit("chybí podpisový blok")
    size2 = struct.unpack_from("<Q", data, cd_off - 24)[0]
    start = cd_off - size2 - 8
    size1 = struct.unpack_from("<Q", data, start)[0]
    assert size1 == size2, "velikosti bloku nesedí"
    p = start + 8
    v2 = None
    while p < cd_off - 24:
        ln = struct.unpack_from("<Q", data, p)[0]
        pid = struct.unpack_from("<I", data, p + 8)[0]
        if pid == V2_ID:
            v2 = data[p + 12:p + 8 + ln]
        p += 8 + ln
    assert v2 is not None, "chybí v2"

    def rd(buf, o):
        n = struct.unpack_from("<I", buf, o)[0]
        return buf[o + 4:o + 4 + n], o + 4 + n

    signers, _ = rd(v2, 0)
    signer, _ = rd(signers, 0)
    signed_data, o = rd(signer, 0)
    sigs, o = rd(signer, o)
    pub_der, o = rd(signer, o)
    sig_entry, _ = rd(sigs, 0)
    alg = struct.unpack_from("<I", sig_entry, 0)[0]
    sig, _ = rd(sig_entry, 4)
    pub = serialization.load_der_public_key(pub_der)
    pub.verify(sig, signed_data, padding.PKCS1v15(), hashes.SHA256())
    digs, o2 = rd(signed_data, 0)
    dig_entry, _ = rd(digs, 0)
    want, _ = rd(dig_entry, 4)
    certs, _ = rd(signed_data, o2)
    cert_der, _ = rd(certs, 0)
    cert = x509.load_der_x509_certificate(cert_der)
    assert cert.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo) == pub_der
    d = bytearray(data[eocd:])
    struct.pack_into("<I", d, 16, start)
    got = digest_sections([data[:start], data[cd_off:eocd], bytes(d)])
    assert got == want, "digest obsahu nesedí"
    assert alg == ALG_RSA_PKCS1_SHA256
    return hashlib.sha256(cert_der).hexdigest()


def check_alignment(path):
    """Nekomprimované položky: data zarovnaná na 4 B, knihovny .so na 16 KiB."""
    data = open(path, "rb").read()
    eocd = find_eocd(data)
    n = struct.unpack_from("<H", data, eocd + 10)[0]
    cd_off = struct.unpack_from("<I", data, eocd + 16)[0]
    p, bad, stored = cd_off, [], 0
    for _ in range(n):
        method = struct.unpack_from("<H", data, p + 10)[0]
        nlen, xlen, clen = struct.unpack_from("<HHH", data, p + 28)
        lho = struct.unpack_from("<I", data, p + 42)[0]
        name = data[p + 46:p + 46 + nlen].decode("utf-8", "replace")
        p += 46 + nlen + xlen + clen
        if method != 0:
            continue
        stored += 1
        lnlen, lxlen = struct.unpack_from("<HH", data, lho + 26)
        off = lho + 30 + lnlen + lxlen
        need = 16384 if name.endswith(".so") else 4
        if off % need:
            bad.append((name, off, need))
    return n, stored, bad


def genkey(keydir):
    os.makedirs(keydir, exist_ok=True)
    key = rsa.generate_private_key(public_exponent=65537, key_size=3072)
    name = x509.Name([
        x509.NameAttribute(NameOID.COMMON_NAME, "STRAYLIGHT"),
        x509.NameAttribute(NameOID.ORGANIZATION_NAME, "Frantisek Novotny"),
        x509.NameAttribute(NameOID.COUNTRY_NAME, "CZ"),
    ])
    now = datetime.datetime(2026, 12, 19, tzinfo=datetime.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now).not_valid_after(now + datetime.timedelta(days=365 * 40))
            .sign(key, hashes.SHA256()))
    with open(os.path.join(keydir, "key.pem"), "wb") as f:
        f.write(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    with open(os.path.join(keydir, "cert.der"), "wb") as f:
        f.write(cert.public_bytes(serialization.Encoding.DER))
    pw = secrets.token_urlsafe(12)
    p12 = pkcs12.serialize_key_and_certificates(b"straylight", key, cert, None,
                                                serialization.BestAvailableEncryption(pw.encode()))
    with open(os.path.join(keydir, "straylight-signing.p12"), "wb") as f:
        f.write(p12)
    with open(os.path.join(keydir, "p12-heslo.txt"), "w") as f:
        f.write(pw + "\n")
    os.chmod(os.path.join(keydir, "key.pem"), 0o600)
    print("otisk SHA-256 certifikátu:", hashlib.sha256(cert.public_bytes(serialization.Encoding.DER)).hexdigest())


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "genkey":
        genkey(sys.argv[2])
    elif cmd == "sign":
        fp = sign(sys.argv[2], sys.argv[3], sys.argv[4])
        assert verify(sys.argv[4]) == fp
        n, stored, bad = check_alignment(sys.argv[4])
        print(f"podepsáno, ověřeno; otisk {fp[:16]}…; položek {n}, nekomprimovaných {stored}, nezarovnaných {len(bad)}")
        for b in bad[:10]:
            print("  NEZAROVNANÉ", b)
    elif cmd == "check":
        print(check_alignment(sys.argv[2]))
    else:
        print(__doc__)
