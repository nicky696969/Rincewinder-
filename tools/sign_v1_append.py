#!/usr/bin/env python3
"""POZOR: pro tělo (Android 4.1) NEPOUŽÍVAT s jarsignerem z JDK 9+. Jeho blok .RSA má podepsané atributy, které Android 4.1
hashuje s tagem 0xA0 místo 0x31 (libcore JarUtils), takže hlásí INSTALL_PARSE_FAILED_NO_CERTIFICATES (v STRAYLIGHT „APK není podepsané“).
Použij tools/sign_pmca.py (nebo apksigner na Aceru). Chování tohoto skriptu je beze změny.

Doplní podpis v1 (JAR, SHA-1 pro Android 4.1) do zarovnaného APK bez posunu existujících položek.
v1append.py SIGNED_COPY.apk ALIGNED_IN.apk OUT.apk  — META-INF/* z kopie podepsané jarsignerem se připojí na konec."""
import shutil, sys, zipfile
signed, aligned, out = sys.argv[1:4]
shutil.copyfile(aligned, out)
with zipfile.ZipFile(signed) as s, zipfile.ZipFile(out, "a") as o:
    have = set(o.namelist())
    for n in s.namelist():
        if n.startswith("META-INF/") and not n.endswith("/") and n not in have:
            o.writestr(n, s.read(n), compress_type=zipfile.ZIP_DEFLATED)
print("v1 připojen:", [n for n in zipfile.ZipFile(out).namelist() if n.startswith("META-INF/")])
