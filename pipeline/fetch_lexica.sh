#!/usr/bin/env bash
# Download the open lexicons into lexica/ (build_lexicon.py reads them). Re-running skips what is there.
# Everything comes from public git repositories (anonymous clones), except the ORACC glossaries,
# which are in the ORACC snapshot on Zenodo (the same one fetch.sh uses for the texts).
set -euo pipefail
cd "$(dirname "$0")/.."
L=lexica
mkdir -p "$L"

# Clone only the files we read: repo dir paths...
files() {
  local repo=$1 dir=$2; shift 2
  if [ ! -d "$L/$dir/.git" ]; then
    git clone -q --depth 1 --filter=blob:none --no-checkout "https://github.com/$repo" "$L/$dir"
  fi
  git -C "$L/$dir" sparse-checkout set --no-cone "$@"
  git -C "$L/$dir" checkout -q
}

files openscriptures/HebrewLexicon hebrew /BrownDriverBriggs.xml /HebrewStrong.xml
files BraydenKO/Jastrow-Klein-Dicts jastrow "/Jastrow/data/01-Merged XML/Jastrow-full.xml"
files andcross-studio/open-library syriac /data/lexicon/syriac/payne-smith-1903.tsv /data/lexicon/syriac/jennings-1926.tsv
files PerseusDL/lexica perseus /CTS_XML_TEI/perseus/pdllex/lat/ls/lat.ls.perseus-eng2.xml '/CTS_XML_TEI/perseus/pdllex/grc/lsj/*.xml'
files blinskey/middle-liddell middle-liddell /Perseus_text_1999.04.0058.xml
files translatable-exegetical-tools/Abbott-Smith abbott-smith /abbott-smith.tei.xml
files biblicalhumanities/Dodson-Greek-Lexicon dodson /dodson.xml

# Coptic Dictionary Online (Comprehensive Coptic Lexicon v1.2): the XML left the repository's
# working tree, so take it from the last commit that has it.
if [ ! -s "$L/coptic.xml" ]; then
  if [ ! -d "$L/coptic/.git" ]; then
    git clone -q --filter=blob:none --no-checkout https://github.com/KELLIA/dictionary "$L/coptic"
  fi
  P=xml/Comprehensive_Coptic_Lexicon-v1.2-2020.xml
  C=$(git -C "$L/coptic" log --all --format=%H -1 -- "$P")
  git -C "$L/coptic" show "$C:$P" > "$L/coptic.xml.part" && mv "$L/coptic.xml.part" "$L/coptic.xml"
fi

# ORACC glossaries: gloss-*.json inside each project's zip in the Zenodo snapshot.
if [ ! -d "$L/oracc" ] && [ -z "${SKIP_ORACC:-}" ]; then
  if [ -d corpora/oracc/jsonzip ]; then
    ln -s "$(pwd)/corpora/oracc" "$L/oracc"
  else
    mkdir -p "$L/oracc.tmp"
    curl -fsSL --retry 5 --retry-delay 10 -A "ane-reader-pipeline" -o "$L/oracc.tmp/all.zip" \
      "https://zenodo.org/records/24336925/files/oracc_jsonzip_all.zip?download=1"
    unzip -q -o "$L/oracc.tmp/all.zip" -d "$L/oracc.tmp" && rm "$L/oracc.tmp/all.zip"
    mv "$L/oracc.tmp" "$L/oracc"
  fi
fi
# ePSD2 (the Sumerian dictionary's glossary) is not in the Zenodo snapshot: try the ORACC servers.
if [ ! -s "$L/epsd2.zip" ]; then
  for u in https://oracc.ub.uni-muenchen.de/json/epsd2.zip https://oracc.museum.upenn.edu/json/epsd2.zip \
           http://oracc.org/json/epsd2.zip; do
    if curl -fsSL --max-time 900 --retry 2 -A "ane-reader-pipeline" -o "$L/epsd2.zip.part" "$u"; then
      mv "$L/epsd2.zip.part" "$L/epsd2.zip"; echo "epsd2 from $u"; break
    fi
    echo "epsd2: $u failed"
  done
  rm -f "$L/epsd2.zip.part"
fi
du -sh "$L"/* 2>/dev/null || true
echo "lexica ready"
