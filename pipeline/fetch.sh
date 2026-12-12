#!/usr/bin/env bash
# Download the corpora into corpora/ (about 3 GB unpacked). Re-running skips what is already there.
# Sefaria and ETCSL are fetched page by page during the build (cached in corpora/cache).
set -euo pipefail
cd "$(dirname "$0")/.."
C=corpora
mkdir -p "$C"/{ebible,cdli,oracc,cache}

get() {  # url dest
  [ -s "$2" ] && return 0
  echo "fetch $1"
  curl -fsSL --retry 5 --retry-delay 10 -A "ane-reader-pipeline" -o "$2.part" "$1" && mv "$2.part" "$2"
}

# Bibles (USFM) from ebible.org
for id in hboWLC grclxx latVUC engjps eng-Brenton engDRA engoke; do
  get "https://ebible.org/Scriptures/${id}_usfm.zip" "$C/ebible/${id}_usfm.zip"
done

# Peshitta (plain text) and Dead Sea Scrolls (Text-Fabric): only the folders we read
sparse() {  # repo dir path
  if [ ! -d "$C/$2/.git" ]; then
    git clone -q --depth 1 --filter=blob:none --sparse "https://github.com/$1" "$C/$2"
  fi
  git -C "$C/$2" sparse-checkout set "$3"
}
sparse ETCBC/peshitta peshitta plain
dss_tf=$(curl -fsSL "https://api.github.com/repos/ETCBC/dss/contents/tf" | python3 -c "
import json,sys
names=[x['name'] for x in json.load(sys.stdin) if x['type']=='dir']
print(sorted(names, key=lambda n: [int(p) if p.isdigit() else 0 for p in n.split('.')])[-1])")
sparse ETCBC/dss dss "tf/$dss_tf"

# Coptic SCRIPTORIUM: metadata and the TreeTagger files (folders and zips) only
if [ ! -d "$C/coptic/.git" ]; then
  git clone -q --depth 1 --filter=blob:none --no-checkout https://github.com/CopticScriptorium/corpora "$C/coptic"
  git -C "$C/coptic" sparse-checkout set --no-cone '/meta.json' '/*/*_TT.zip' '/*/*_TT/'
  git -C "$C/coptic" checkout -q
fi

# ORACC Sign List (CC0), for writing transliterations in cuneiform signs
mkdir -p "$C/osl"
get https://raw.githubusercontent.com/oracc/osl/master/00lib/osl.asl "$C/osl/osl.asl"

# CDLI bulk dump (Git LFS files, served by media.githubusercontent.com)
get https://media.githubusercontent.com/media/cdli-gh/data/master/cdliatf_unblocked.atf "$C/cdli/cdliatf_unblocked.atf"
get https://media.githubusercontent.com/media/cdli-gh/data/master/cdli_cat.csv "$C/cdli/cdli_cat.csv"

# ORACC snapshot on Zenodo: project JSON and translation pages
Z=https://zenodo.org/records/24336925/files
if [ ! -d "$C/oracc/jsonzip" ]; then
  get "$Z/oracc_jsonzip_all.zip?download=1" "$C/oracc/all.zip"
  unzip -q -o "$C/oracc/all.zip" -d "$C/oracc" && rm "$C/oracc/all.zip"
fi
if [ ! -d "$C/oracc/translations" ]; then
  get "$Z/oracc_html_translations.zip?download=1" "$C/oracc/tr.zip"
  mkdir -p "$C/oracc/translations"
  unzip -q -o "$C/oracc/tr.zip" -d "$C/oracc/translations" && rm "$C/oracc/tr.zip"
fi
# The zip may hold one more folder level; keep the layout translations/<project>/<sub>/<id>.html
if [ -d "$C/oracc/translations/oracc_html_translations" ]; then
  mv "$C/oracc/translations/oracc_html_translations"/* "$C/oracc/translations/" && rmdir "$C/oracc/translations/oracc_html_translations"
fi
# Versification (STEPBible TVTMS, CC BY) and cross-references (OpenBible.info, CC BY)
mkdir -p "$C/xrefs"
get "https://raw.githubusercontent.com/STEPBible/STEPBible-Data/master/Versification/TVTMS%20-%20Translators%20Versification%20Traditions%20with%20Methodology%20for%20Standardisation%20for%20Eng%2BHeb%2BLat%2BGrk%2BOthers%20-%20STEPBible.org%20CC%20BY.txt" "$C/xrefs/tvtms.txt" || echo "TVTMS download failed"
get https://a.openbible.info/data/cross-references.zip "$C/xrefs/cross-references.zip" || echo "OpenBible download failed"

find "$C/oracc" -maxdepth 2 -type d | head -5
echo "corpora ready"
