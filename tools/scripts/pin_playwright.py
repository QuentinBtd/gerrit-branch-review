#!/usr/bin/env python3
# Copyright (C) 2026 The branch-review Authors
# SPDX-License-Identifier: Apache-2.0
"""Aligns the Playwright image of integration/blackbox.py with playwright-core.

integration/ui/package.json is authoritative (Renovate bumps it); this script rewrites the image
tag and its multi-arch digest. Renovate cannot bump the image itself: the registry publishes no
release date, so minimumReleaseAge would hold the image back and split the update.
"""

import json
import pathlib
import re
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
PACKAGE = ROOT / "integration" / "ui" / "package.json"
TARGET = ROOT / "integration" / "blackbox.py"
PIN = re.compile(r'(mcr\.microsoft\.com/playwright:)v[0-9.]+(-noble"\s*"@)sha256:[a-f0-9]{64}')


def image_digest(tag):
    req = urllib.request.Request(
        "https://mcr.microsoft.com/v2/playwright/manifests/" + tag,
        method="HEAD",
        headers={
            "Accept": "application/vnd.oci.image.index.v1+json, "
            "application/vnd.docker.distribution.manifest.list.v2+json",
        },
    )
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.headers["Docker-Content-Digest"]


def main():
    version = json.loads(PACKAGE.read_text())["dependencies"]["playwright-core"]
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise SystemExit("playwright-core must be pinned to an exact version, got %s" % version)
    digest = image_digest("v%s-noble" % version)
    if not re.fullmatch(r"sha256:[a-f0-9]{64}", digest or ""):
        raise SystemExit("no valid digest for the Playwright image v%s-noble" % version)
    text, count = PIN.subn(r"\g<1>v%s\g<2>%s" % (version, digest), TARGET.read_text())
    if count != 1:
        raise SystemExit("expected one Playwright image pin in %s, found %d" % (TARGET, count))
    TARGET.write_text(text)


if __name__ == "__main__":
    main()
