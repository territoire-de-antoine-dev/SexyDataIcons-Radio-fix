#!/usr/bin/env python3
"""Remplace/ajoute un dex en tête d'un APK sans rien décompiler.

Le nouveau dex devient classes.dex ; les dex d'origine sont décalés (classes2, classes3...).
ART/Dalvik prend la PREMIÈRE définition d'une classe : les classes du patch
(N78Monitor, LinkClassifier...) masquent donc celles de l'APK d'origine.

usage: repack.py ORIGINAL.apk PATCH.dex OUTPUT.apk
"""
import re
import sys
import zipfile

src, patch_dex, dst = sys.argv[1:4]

def dex_index(name):
    m = re.fullmatch(r"classes(\d*)\.dex", name)
    if not m:
        return None
    return int(m.group(1) or 1)

with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
    infos = zin.infolist()
    dexes = sorted((i for i in infos if dex_index(i.filename)), key=lambda i: dex_index(i.filename))

    # 1) le dex du patch en premier
    with open(patch_dex, "rb") as f:
        zout.writestr(zipfile.ZipInfo("classes.dex", (1981, 1, 1, 0, 0, 0)), f.read(), zipfile.ZIP_DEFLATED)

    # 2) dex d'origine décalés
    for n, info in enumerate(dexes, start=2):
        new = zipfile.ZipInfo(f"classes{n}.dex", (1981, 1, 1, 0, 0, 0))
        zout.writestr(new, zin.read(info), zipfile.ZIP_DEFLATED)

    # 3) tout le reste à l'identique (resources.arsc reste STORED), sans ancienne signature
    for info in infos:
        name = info.filename
        if dex_index(name) or re.match(r"META-INF/[^/]+\.(SF|RSA|DSA|EC|MF)$", name):
            continue
        out = zipfile.ZipInfo(name, info.date_time)
        out.compress_type = info.compress_type
        out.external_attr = info.external_attr
        zout.writestr(out, zin.read(info))

print(f"OK : {dst} ({len(dexes)} dex d'origine décalés, patch en classes.dex)")
