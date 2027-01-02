#!/usr/bin/env bash
set -euo pipefail
: "${HF_TOKEN:?Configure the HF_TOKEN Actions secret}"
dir=app/src/main/bindings/vox/upstream/vox-bundle
mkdir -p "$dir"
base=https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF/resolve/main
aria2c --continue=true --auto-file-renaming=false --allow-overwrite=true --header="Authorization: Bearer $HF_TOKEN" --dir="$dir" --out=vox.gguf "$base/VoxNexus-MT-0.6B-Q4_0.gguf"
echo "8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97  $dir/vox.gguf" | sha256sum --check
for file in LICENSE NOTICE GEMMA_TERMS; do
  aria2c --continue=true --auto-file-renaming=false --allow-overwrite=true --header="Authorization: Bearer $HF_TOKEN" --dir="$dir" --out="VoxNexus-$file.txt" "$base/$file"
done
