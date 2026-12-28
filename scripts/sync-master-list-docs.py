#!/usr/bin/env python3
"""Aligns the documentation and the tests with a new embedded BSI Master List.

Called by scripts/update-trust-store.sh, which has already verified the CMS signature and the
anchoring of the signer: this script checks neither, do not run it on its own.

All-or-nothing: every edit is prepared in memory, and each pattern must be found exactly
once; otherwise nothing is written and the exit status is non-zero. Without --apply, only
the summary is printed. Dependencies: Python 3 standard library, openssl 3.
"""

import argparse
import hashlib
import re
import subprocess
import sys
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

ML_NAME = "de-bsi-master-list.ml"
TESTS = "core/src/test/kotlin/io/github/mgdx/sceau/core/trust"
OPENSSL_DATE = "%b %d %H:%M:%S %Y GMT"


def die(message):
    sys.exit(f"FAILED: {message}")


def openssl(*args, data=None):
    result = subprocess.run(["openssl", *args], input=data, capture_output=True, check=False)
    if result.returncode != 0:
        die(f"openssl {args[0]}: {result.stderr.decode(errors='replace').strip()[:200]}")
    return result.stdout


def tlv(data, start):
    """(start of the value, end of the value) of the DER element at [start]."""
    length, value = data[start + 1], start + 2
    if length & 0x80:
        count = length & 0x7F
        length, value = int.from_bytes(data[value : value + count], "big"), value + count
    if value + length > len(data):
        die("malformed CscaMasterList")
    return value, value + length


def certificates(ml):
    """{SHA-256: DER} of the CscaMasterList: SEQUENCE { version, SET OF Certificate }."""
    content = openssl("cms", "-verify", "-noverify", "-inform", "DER", "-in", str(ml))
    position, _ = tlv(content, 0)
    _, position = tlv(content, position)
    position, end = tlv(content, position)
    found, count = {}, 0
    while position < end:
        _, following = tlv(content, position)
        der = content[position:following]
        found[hashlib.sha256(der).hexdigest()] = der
        position, count = following, count + 1
    return found, count


class Certificate:
    def __init__(self, der):
        text = openssl("x509", "-inform", "DER", "-noout", "-text", "-nameopt", "RFC2253", data=der).decode(errors="replace")
        country = re.search(r"Issuer:.*?\bC=([A-Za-z]+)", text)
        self.country = country.group(1).upper() if country else "??"
        self.explicit_ec = "Field Type:" in text
        self.negative_serial = bool(re.search(r"Serial Number:\s*(\(Negative\)|-)", text))
        self.is_ca = "CA:TRUE" in text and "Certificate Sign" in text
        end = re.search(r"Not After\s*: (.*)", text).group(1).strip()
        self.end = datetime.strptime(end, OPENSSL_DATE).replace(tzinfo=timezone.utc)


def by_country(certs):
    counts = Counter(c.country for c in certs)
    return ", ".join(name + (f" ×{n}" if n > 1 else "") for name, n in sorted(counts.items())) or "none"


class Edits:
    """Edits prepared in memory, written together."""

    def __init__(self, root):
        self.root, self.texts = root, {}

    def replace(self, path, pattern, replacement):
        text = self.texts.get(path) or (self.root / path).read_text(encoding="utf-8")
        text, count = re.subn(pattern, lambda _: replacement, text, flags=re.M)
        if count != 1:
            die(f"{path}: pattern found {count} times instead of once (format changed, adapt the script): {pattern}")
        self.texts[path] = text

    def write(self):
        for path, text in self.texts.items():
            (self.root / path).write_text(text, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--old", type=Path, required=True, help="list documented so far")
    parser.add_argument("--new", type=Path, required=True)
    parser.add_argument("--member", required=True, help="name of the .ml file in the archive")
    parser.add_argument("--archive-sha256", required=True)
    parser.add_argument("--archive-version", default="", help="v= parameter of the BSI page")
    parser.add_argument("--signing-time", required=True, help="as printed by openssl")
    parser.add_argument("--files-row", required=True)
    parser.add_argument("--provenance-row", required=True)
    parser.add_argument("--today", required=True)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()

    (old, _), (new, count) = certificates(args.old), certificates(args.new)
    if len(new) != count:
        die(f"{count - len(new)} duplicate certificate(s) in the list: update the tests by hand")
    with ThreadPoolExecutor(4) as pool:
        old_info = dict(zip(old, pool.map(Certificate, old.values())))
        new_info = dict(zip(new, pool.map(Certificate, new.values())))

    signed = datetime.strptime(args.signing_time, OPENSSL_DATE)
    day = signed.strftime("%Y-%m-%d")
    signed_utc = signed.replace(tzinfo=timezone.utc)
    added = [new_info[h] for h in new if h not in old]
    removed = [old_info[h] for h in old if h not in new]
    countries = {c.country for c in new_info.values()}
    old_countries = {c.country for c in old_info.values()}

    # Certificates also embedded as single files, which keep priority over the Master List.
    trust = args.root / "core/src/main/resources/trust"
    singles = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in trust.glob("*.der")}
    ants = sum(1 for name, sha in singles.items() if name.startswith("ants-") and sha in new)
    national = sum(1 for name, sha in singles.items() if not name.startswith("ants-") and sha in new)
    from_list = count - ants - national

    not_ca = [c for c in added if not c.is_ca]
    not_expired = [c for c in removed if c.end > signed_utc]
    issuers = f"{len(countries)} issuers"
    changes = [f"+{', '.join(sorted(countries - old_countries))}"] if countries - old_countries else []
    changes += [f"−{', '.join(sorted(old_countries - countries))}"] if old_countries - countries else []
    issuers += f" ({'; '.join(changes)})" if changes else " (none added or removed)"
    summary = f"{count} certificates (+{len(added)}, −{len(removed)}), {issuers}. Additions: {by_country(added)}"
    if added and not not_ca:
        summary += "; all have `basicConstraints` cA=TRUE and `keyUsage` keyCertSign"
    elif not_ca:
        summary += f"; **without cA=TRUE or keyCertSign**: {by_country(not_ca)}"
    summary += f". Removals: {by_country(removed)}"
    if removed and not not_expired:
        summary += "; all had expired at the signing date"
    elif not_expired:
        summary += f"; **still valid at the signing date**: {by_country(not_expired)}"
    summary += "."
    print(f"  {summary}")

    sha = hashlib.sha256(args.new.read_bytes()).hexdigest()
    version = f"archive `v={args.archive_version}`" if args.archive_version else "archive version not recorded"
    url = "https://www.bsi.bund.de/SharedDocs/Downloads/DE/BSI/ElekAusweise/CSCA/GermanMasterList.zip?__blob=publicationFile"
    url += f"&v={args.archive_version}" if args.archive_version else ""
    block = f"""- Archive: <{url}>,
  observed SHA-256 of the archive `{args.archive_sha256}`.
- File: `{args.member}` extracted from the archive, {args.new.stat().st_size:,} bytes, signed on
  {day}, redistributed **unchanged** and only renamed. The BSI does not publish a fingerprint
  for the file: integrity relies on the CMS signature and on the signer anchoring
  described below.
- Contents: {count} CSCA certificates and link certificates from {len(countries)} issuers, all readable by
  BouncyCastle. EC keys with explicit curve parameters: {sum(c.explicit_ec for c in new_info.values())}; negative serial numbers: {sum(c.negative_serial for c in new_info.values())}.
  Certificates also embedded as single files, which keep their own source: {ants} from ANTS,
  {national} from national publications.
- Downloaded on {args.today}.
"""
    edits = Edits(args.root)
    doc = "docs/trust-store.md"
    edits.replace(doc, rf"^\| `{re.escape(ML_NAME)}` \| CSCA Master List .*$", args.files_row)
    edits.replace(doc, rf"^\| `{re.escape(ML_NAME)}` \| `GermanMasterList\.zip` .*$", args.provenance_row)
    edits.replace(doc, r"^- Archive: <https://www\.bsi\.bund\.de/(?:.*\n)+?- Downloaded on \d{4}-\d\d-\d\d\.\n", block)
    history = f"| {args.today} | `{args.member}` ({version}), SHA-256 `{sha}` | {summary} |"
    text = edits.texts[doc]
    table = re.search(r"^#### History\n\n(?:\|.*\n)+", text, flags=re.M)
    if not table:
        die(f"{doc}: “History” table not found")
    edits.texts[doc] = text[: table.end()] + history + "\n" + text[table.end() :]

    sources = "docs/trust-sources.md"
    edits.replace(
        sources,
        r"\d{4}-\d\d-\d\d \(checked on \d{4}-\d\d-\d\d\) \| \d+ / \d+ \| 0 \(already embedded\) \| `CN=CSCA Master List Signer`",
        f"{day} (checked on {args.today}) | {count} / {len(countries)} | 0 (already embedded) | `CN=CSCA Master List Signer`",
    )
    edits.replace(sources, r"(?<=GermanMasterList\.zip\?__blob=publicationFile)(?:&v=\d+)?(?=> \(ZIP)", url.partition("publicationFile")[2])

    store_test, list_test = f"{TESTS}/TrustStoreTest.kt", f"{TESTS}/MasterListTest.kt"
    edits.replace(store_test, r'Instant\.parse\("[^"]+"\), info!!\.signingTime', f'Instant.parse("{signed:%Y-%m-%dT%H:%M:%SZ}"), info!!.signingTime')
    edits.replace(store_test, r"assertEquals\(\d+, info\.certificateCount\)", f"assertEquals({count}, info.certificateCount)")
    edits.replace(
        store_test,
        r"// \d+ certificates, of which \d+ are already provided by ANTS and \d+ by the",
        f"// {count} certificates, of which {ants} are already provided by ANTS and {national} by the",
    )
    edits.replace(store_test, r"assertEquals\(\d+, embedded\.size\)", f"assertEquals({from_list}, embedded.size)")
    edits.replace(store_test, r"assertEquals\(\d+, store\.anchors\.size\)", f"assertEquals({from_list + len(singles)}, store.anchors.size)")
    edits.replace(list_test, r"The real BSI Master List \(\d+ certificates\)", f"The real BSI Master List ({count} certificates)")
    edits.replace(list_test, r"assertEquals\(\d+, list\.info\.certificateCount\)\n(?=\s+assertTrue\(list\.info\.certificateCount < TrustStores)",
                  f"assertEquals({count}, list.info.certificateCount)\n")
    edits.replace("core/src/main/kotlin/io/github/mgdx/sceau/core/trust/TrustStore.kt", r"embedded BSI: \d+\)", f"embedded BSI: {count})")

    if args.apply:
        edits.write()
        print("  updated: " + ", ".join(edits.texts))
    else:
        print("  to update with --apply: " + ", ".join(edits.texts))


if __name__ == "__main__":
    main()
