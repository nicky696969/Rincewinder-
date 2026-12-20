#!/usr/bin/env python3
"""Podpis APK pro tělo Sony A7 II (Android 4.1.2 = API 16) bez Android SDK: podpis v1 (JAR) tak, jak ho dělá apksigner.

Proč (20. 12. 2026): JDK 9+ `jarsigner` dává do bloku .RSA podepsané atributy (contentType, signingTime, messageDigest,
CMSAlgorithmProtection). Android 4.1 (Harmony JarUtils) je při ověření hashuje s implicitním tagem [0] (0xA0) místo
SET OF (0x31), podpis nesedí, padne SecurityException a PackageParser vrátí INSTALL_PARSE_FAILED_NO_CERTIFICATES
(STRAYLIGHT: „APK není podepsané“). Doloženo hláškou z těla a ze zdroje libcore jellybean (JarUtils.java:143-171,
pokus s dekodérem Harmony). OID algoritmu (sha1WithRSAEncryption i rsaEncryption) Android 4.1 přijme oba.
Tenhle nástroj dělá to, co apksigner: MANIFEST.MF a .SF se SHA-1, PKCS#7 bez podepsaných atributů, SHA-1 + rsaEncryption.

Na Aceru se dál podepisuje `tools/build.ps1` (apksigner, --min-sdk-version 16). Tohle je pro cloud, kde SDK není.

    sign_pmca.py sign --ks KLIC.keystore --pass-file KLIC.pass [--name CERT] VSTUP_nepodepsany.apk VYSTUP.apk
    sign_pmca.py check [--expect-cert SHA256] APK   # přečte to Android 4.1? digesty, podpis, otisk (proti docs/SIGNING.md)
    sign_pmca.py --selftest         # dočasný klíč a APK: podpis projde, blok ve stylu jarsigneru se odmítne

Úložiště klíče: PKCS#12 (keytool -storetype PKCS12, výchozí od JDK 9). Vstup má být zarovnaný (zipalign) a bez META-INF
podpisu; podpisové soubory se připojí na konec, zarovnání ostatních položek zůstane (jako u apksigneru).
Potřebuje: cryptography, asn1crypto (pip install --break-system-packages asn1crypto).
"""
import argparse
import base64
import hashlib
import os
import re
import shutil
import sys
import tempfile
import zipfile

from asn1crypto import algos, cms, core
from asn1crypto import x509 as ax509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.serialization import pkcs12

OID_RSA_ENCRYPTION = "1.2.840.113549.1.1.1"
OID_SHA1_RSA = "1.2.840.113549.1.1.5"
OID_SHA1 = "1.3.14.3.2.26"
SIG_FILE = re.compile(r"^META-INF/([^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]*|MANIFEST\.MF)$", re.I)
CREATED_BY = "1.0 (Android)"


def b64sha1(data):
    return base64.b64encode(hashlib.sha1(data).digest()).decode("ascii")


def attr(name, value):
    """Řádek manifestu zalomený na 72 bajtů (pokračování začíná mezerou), bez dělení znaku UTF-8."""
    raw = ("%s: %s" % (name, value)).encode("utf-8")
    out, limit = [], 72
    while len(raw) > limit:
        cut = limit
        while cut > 1 and (raw[cut] & 0xC0) == 0x80:      # nerozdělit vícebajtový znak
            cut -= 1
        out.append(raw[:cut])
        raw = raw[cut:]
        limit = 71                                         # pokračovací řádek: mezera + 71 bajtů
    out.append(raw)
    return b"\r\n ".join(out) + b"\r\n"


def build_manifest(zf):
    """(MANIFEST.MF, .SF) se SHA-1 pro všechny soubory kromě podpisových."""
    mf = attr("Manifest-Version", "1.0") + attr("Created-By", CREATED_BY) + b"\r\n"
    sections = []
    for info in zf.infolist():
        name = info.filename
        if name.endswith("/") or SIG_FILE.match(name):
            continue
        sec = attr("Name", name) + attr("SHA1-Digest", b64sha1(zf.read(name))) + b"\r\n"
        sections.append((name, sec))
        mf += sec
    sf = (attr("Signature-Version", "1.0") + attr("Created-By", CREATED_BY)
          + attr("SHA1-Digest-Manifest", b64sha1(mf)) + b"\r\n")
    for name, sec in sections:
        sf += attr("Name", name) + attr("SHA1-Digest", b64sha1(sec)) + b"\r\n"
    return mf, sf


def pkcs7_block(sf, key, cert_der):
    """PKCS#7 SignedData jako apksigner pro minSdk < 18: odpojený obsah, bez podepsaných atributů, SHA-1 + rsaEncryption."""
    cert = ax509.Certificate.load(cert_der)
    sig = key.sign(sf, padding.PKCS1v15(), hashes.SHA1())
    sha1 = algos.DigestAlgorithm({"algorithm": "sha1", "parameters": core.Null()})
    signer = cms.SignerInfo({
        "version": "v1",
        "sid": cms.SignerIdentifier({"issuer_and_serial_number": cms.IssuerAndSerialNumber({
            "issuer": cert.issuer, "serial_number": cert.serial_number})}),
        "digest_algorithm": sha1,
        "signature_algorithm": algos.SignedDigestAlgorithm({"algorithm": "rsassa_pkcs1v15", "parameters": core.Null()}),
        "signature": sig,
    })
    sd = cms.SignedData({
        "version": "v1",
        "digest_algorithms": [sha1],
        "encap_content_info": {"content_type": "data"},
        "certificates": [cert],
        "signer_infos": [signer],
    })
    return cms.ContentInfo({"content_type": "signed_data", "content": sd}).dump()


def load_key(ks, pass_file):
    pw = open(pass_file, "rb").read().strip()
    key, cert, _ = pkcs12.load_key_and_certificates(open(ks, "rb").read(), pw)
    if key is None or cert is None:
        raise SystemExit("úložiště neobsahuje klíč a certifikát: " + ks)
    return key, cert.public_bytes(serialization.Encoding.DER)


def sign(src, dst, key, cert_der, name="CERT"):
    name = name.upper()
    if not re.match(r"^[A-Z0-9_-]{1,8}$", name):
        raise SystemExit("--name: 1-8 znaků A-Z 0-9 _ -")
    with zipfile.ZipFile(src) as zf:
        old = [n for n in zf.namelist() if SIG_FILE.match(n)]
        if old:
            raise SystemExit("vstup už má podpis v1 (%s); podepisuj nepodepsané zarovnané APK" % ", ".join(old))
        mf, sf = build_manifest(zf)
    rsa = pkcs7_block(sf, key, cert_der)
    tmp = dst + ".part"
    shutil.copyfile(src, tmp)
    with zipfile.ZipFile(tmp, "a") as o:
        o.writestr("META-INF/MANIFEST.MF", mf, compress_type=zipfile.ZIP_DEFLATED)
        o.writestr("META-INF/%s.SF" % name, sf, compress_type=zipfile.ZIP_DEFLATED)
        o.writestr("META-INF/%s.RSA" % name, rsa, compress_type=zipfile.ZIP_DEFLATED)
    os.replace(tmp, dst)


def parse_sections(text):
    """Sekce manifestu → (hlavní atributy, {jméno: atributy}, {jméno: přesné bajty sekce})."""
    raw_sections = re.split(rb"(?<=\r\n)\r\n", text)
    main, entries, exact = {}, {}, {}
    pos = 0
    for i, blob in enumerate(raw_sections):
        sec_bytes = blob + (b"\r\n" if i < len(raw_sections) - 1 else b"")
        pos += len(sec_bytes)
        lines = blob.decode("utf-8").replace("\r\n ", "").split("\r\n")
        attrs = {}
        for ln in lines:
            if ": " in ln:
                k, v = ln.split(": ", 1)
                attrs[k] = v
        if i == 0:
            main = attrs
        elif "Name" in attrs:
            entries[attrs["Name"]] = attrs
            exact[attrs["Name"]] = sec_bytes
    return main, entries, exact


def check(path, quiet=False, expect_cert=None):
    """Vrátí seznam problémů (prázdný = tělo s Androidem 4.1 podpis přečte). Vypíše otisk certifikátu."""
    problems, notes = [], []
    with zipfile.ZipFile(path) as zf:
        names = zf.namelist()
        sfs = [n for n in names if re.match(r"^META-INF/[^/]+\.SF$", n, re.I)]
        if "META-INF/MANIFEST.MF" not in names or len(sfs) != 1:
            return ["chybí MANIFEST.MF nebo není právě jeden .SF (%s)" % sfs]
        base = sfs[0][:-3]
        blocks = [n for n in names if n.upper() in (base.upper() + ".RSA",)]
        if not blocks:
            return ["chybí blok %s.RSA (jiný než RSA klíč tělo nepodpoří tak, jak to tady počítáme)" % base]
        mf, sf, blk = zf.read("META-INF/MANIFEST.MF"), zf.read(sfs[0]), zf.read(blocks[0])
        ci = cms.ContentInfo.load(blk)
        if ci["content_type"].native != "signed_data":
            return ["blok není SignedData"]
        sd = ci["content"]
        sis = sd["signer_infos"]
        if len(sis) != 1:
            problems.append("podepisujících je %d, čekám 1" % len(sis))
        si = sis[0]
        if si["signed_attrs"].native is not None and len(si["signed_attrs"]) > 0:
            problems.append("blok má podepsané atributy (%s): Android 4.1 je hashuje s tagem 0xA0 místo 0x31, podpis "
                            "nesedí → NO_CERTIFICATES (styl JDK jarsigneru)"
                            % ", ".join(str(a["type"].native) for a in si["signed_attrs"]))
        if si["digest_algorithm"]["algorithm"].dotted != OID_SHA1:
            problems.append("digest %s místo SHA-1 (Android 4.1 umí jen SHA-1)" % si["digest_algorithm"]["algorithm"].native)
        if si["signature_algorithm"]["algorithm"].dotted not in (OID_RSA_ENCRYPTION, OID_SHA1_RSA):
            problems.append("algoritmus podpisu %s: Android 4.1 zná pro SHA-1 jen rsaEncryption a sha1WithRSAEncryption"
                            % si["signature_algorithm"]["algorithm"].native)
        elif si["signature_algorithm"]["algorithm"].dotted != OID_RSA_ENCRYPTION:
            notes.append("algoritmus sha1WithRSAEncryption: Android 4.1 ho přijme, apksigner píše rsaEncryption")
        if sd["encap_content_info"]["content"].native is not None:
            problems.append("blok nese obsah (čekám odpojený podpis)")
        certs = [c.chosen for c in sd["certificates"]]
        if not certs:
            return problems + ["blok nemá certifikát"]
        sid = si["sid"]
        ias = sid.chosen if sid.name == "issuer_and_serial_number" else None
        mine = [c for c in certs if ias is not None
                and c.issuer == ias["issuer"] and c.serial_number == ias["serial_number"].native]
        if not mine:
            return problems + ["podepisující (issuer + serial) není mezi certifikáty bloku: Android 4.1 vrátí null"]
        cert_der = mine[0].dump()
        crit = [e["extn_id"].native for e in (mine[0]["tbs_certificate"]["extensions"] or []) if e["critical"].native]
        if crit:
            problems.append("certifikát má kritická rozšíření (%s): Android 4.1 je odmítne" % ", ".join(crit))
        from cryptography import x509
        pub = x509.load_der_x509_certificate(cert_der).public_key()
        try:
            pub.verify(si["signature"].native, sf, padding.PKCS1v15(), hashes.SHA1())
        except Exception as e:
            problems.append("podpis .SF nesedí s certifikátem (%s)" % e.__class__.__name__)
        sf_main, sf_entries, _ = parse_sections(sf)
        mf_main, mf_entries, mf_exact = parse_sections(mf)
        whole = sf_main.get("SHA1-Digest-Manifest")
        if whole != b64sha1(mf):
            bad = [n for n, a in sf_entries.items() if a.get("SHA1-Digest") != b64sha1(mf_exact.get(n, b""))]
            if whole is None or bad:
                problems.append("digest manifestu v .SF nesedí (%d sekcí špatně)" % len(bad))
        files = [i.filename for i in zf.infolist() if not i.filename.endswith("/") and not SIG_FILE.match(i.filename)]
        missing = [n for n in files if n not in mf_entries]
        if missing:
            problems.append("soubory bez digestu v manifestu: %s" % ", ".join(missing[:5]))
        wrong = [n for n in files if n in mf_entries and mf_entries[n].get("SHA1-Digest") != b64sha1(zf.read(n))]
        if wrong:
            problems.append("digest nesedí s obsahem: %s" % ", ".join(wrong[:5]))
    fp = hashlib.sha256(cert_der).hexdigest()
    if expect_cert and fp != expect_cert.replace(":", "").lower():
        problems.append("otisk certifikátu %s nesedí s očekávaným %s (jiný klíč = v těle odinstalace)" % (fp, expect_cert))
    if not quiet:
        print("certifikát SHA-256:", fp)
        for n in notes:
            print("pozn.:", n)
        print("OK: Android 4.1 podpis přečte" if not problems else "CHYBA:\n  " + "\n  ".join(problems))
    return problems


def selftest():
    import datetime
    from cryptography import x509
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.x509.oid import NameOID
    d = tempfile.mkdtemp()
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    nm = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "selftest")])
    now = datetime.datetime(2026, 12, 20, tzinfo=datetime.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(nm).issuer_name(nm).public_key(key.public_key())
            .serial_number(1).not_valid_before(now).not_valid_after(now + datetime.timedelta(days=30))
            .sign(key, hashes.SHA256()))
    cder = cert.public_bytes(serialization.Encoding.DER)
    src = os.path.join(d, "in.apk")
    long_name = "assets/" + "x" * 90 + ".bin"                 # zalomení řádků manifestu
    with zipfile.ZipFile(src, "w") as z:
        z.writestr("AndroidManifest.xml", b"\x03\x00manifest")
        z.writestr("classes.dex", b"dex\n035\x00" + b"\x01" * 100)
        z.writestr("META-INF/services/x", b"keep")
        z.writestr(long_name, b"long")
        z.writestr("res/raw/čeština.txt", "příliš žluťoučký kůň úpěl ďábelské ódy " * 3)
    fails = 0

    def ok(name, cond):
        nonlocal fails
        print(("PASS " if cond else "FAIL ") + name)
        fails += 0 if cond else 1

    out = os.path.join(d, "out.apk")
    sign(src, out, key, cder, "AEWB")
    ok("podpis projde kontrolou", check(out, quiet=True) == [])
    fp = hashlib.sha256(cder).hexdigest()
    ok("očekávaný otisk sedí", check(out, quiet=True, expect_cert=fp) == [])
    ok("cizí otisk odhalen", any("nesedí s očekávaným" in p for p in check(out, quiet=True, expect_cert="00" * 32)))
    with zipfile.ZipFile(out) as z:
        mf = z.read("META-INF/MANIFEST.MF")
        ok("dlouhé jméno zalomené na 72 bajtů", max(len(l) for l in mf.split(b"\r\n")) <= 72)
        ok("META-INF/services zůstává podepsané", b"Name: META-INF/services/x" in mf)
        ok("podpisové soubory na konci", z.namelist()[-3:] == ["META-INF/MANIFEST.MF", "META-INF/AEWB.SF", "META-INF/AEWB.RSA"])
    # blok ve stylu jarsigneru (podepsané atributy) se musí odmítnout
    with zipfile.ZipFile(out) as z:
        sf = z.read("META-INF/AEWB.SF")
    ci = cms.ContentInfo.load(pkcs7_block(sf, key, cder))
    si = ci["content"]["signer_infos"][0]
    si["signed_attrs"] = cms.CMSAttributes([cms.CMSAttribute({"type": "content_type", "values": ["data"]})])
    bad = os.path.join(d, "bad.apk")
    shutil.copyfile(src, bad)
    with zipfile.ZipFile(bad, "a") as o:
        with zipfile.ZipFile(out) as z:
            o.writestr("META-INF/MANIFEST.MF", z.read("META-INF/MANIFEST.MF"))
            o.writestr("META-INF/AEWB.SF", sf)
        o.writestr("META-INF/AEWB.RSA", cms.ContentInfo.load(ci.dump()).dump())
    ok("blok s podepsanými atributy odmítnut", any("podepsané atributy" in p for p in check(bad, quiet=True)))
    # změněný obsah
    tam = os.path.join(d, "tam.apk")
    with zipfile.ZipFile(out) as z, zipfile.ZipFile(tam, "w") as o:
        for i in z.infolist():
            o.writestr(i, b"dex\n035\x00" + b"\x02" * 100 if i.filename == "classes.dex" else z.read(i.filename))
    ok("změněný classes.dex odhalen", any("nesedí s obsahem" in p for p in check(tam, quiet=True)))
    try:
        sign(out, os.path.join(d, "twice.apk"), key, cder)
        ok("podepsaný vstup odmítnut", False)
    except SystemExit:
        ok("podepsaný vstup odmítnut", True)
    shutil.rmtree(d)
    print("sign_pmca selftest:", "OK" if fails == 0 else "%d CHYB" % fails)
    return fails


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "--selftest":
        sys.exit(1 if selftest() else 0)
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("sign")
    s.add_argument("--ks", required=True)
    s.add_argument("--pass-file", required=True)
    s.add_argument("--name", default="CERT")
    s.add_argument("--expect-cert", help="SHA-256 certifikátu podle docs/SIGNING.md")
    s.add_argument("src")
    s.add_argument("dst")
    c = sub.add_parser("check")
    c.add_argument("--expect-cert", help="SHA-256 certifikátu podle docs/SIGNING.md")
    c.add_argument("apk")
    a = ap.parse_args()
    if a.cmd == "sign":
        key, cder = load_key(a.ks, a.pass_file)
        sign(a.src, a.dst, key, cder, a.name)
        sys.exit(1 if check(a.dst, expect_cert=a.expect_cert) else 0)
    sys.exit(1 if check(a.apk, expect_cert=a.expect_cert) else 0)


if __name__ == "__main__":
    main()
