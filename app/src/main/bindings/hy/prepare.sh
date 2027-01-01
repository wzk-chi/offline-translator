#!/usr/bin/env bash
# Invoked on the Actions runner before the Android container starts.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p upstream
fetch() {
  local name=$1 url=$2 digest=$3
  local archive="$name.tar.gz"
  if [[ ! -f "$archive" ]] || ! echo "$digest  $archive" | sha256sum --check --status; then
    aria2c --continue=true --allow-overwrite=true --auto-file-renaming=false -o "$archive" "$url"
    echo "$digest  $archive" | sha256sum --check
  fi
  mkdir -p "upstream/$name"
  tar -xzf "$archive" --strip-components=1 -C "upstream/$name"
}
fetch translator https://codeload.github.com/DavidVentura/translator-rs/tar.gz/e0ceb1c17319ab778552e5ff8aa1d1e051e94a3a e43d2bfd1ace6b5320be948841a2da2d7a17c128b6209223e1a231de20d3e2e3
fetch llama https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/v1.3.0 dd8df5a3c2ce85d42f6a5fbaedfaac9211916fa39c1ed5b2ddf34bbc6b1f097c
patch -d upstream/llama -p1 --batch < q2_0c.patch
patch -d upstream/translator -p1 --batch < translator.patch
cp engine.rs upstream/translator/crates/translator-translate/src/bergamot.rs
cp languages.json upstream/translator/crates/translator-core/src/hy_languages.json
