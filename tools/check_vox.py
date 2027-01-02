"""Offline invariants for the Android catalog, engine, and first-run download manifest."""
import json
import re
import sys
import tomllib
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import catalog_base
import download_offline

MAIN = ROOT / "app/src/main"
ASSETS = MAIN / "assets"
NATIVE = MAIN / "bindings"
VOX = NATIVE / "vox"
APP = MAIN / "java/dev/davidv/translator"


def read(path):
    return path.read_text(encoding="utf-8")


def check_models():
    store = read(APP / "VoxModel.kt")
    bundle = read(ROOT / "tools/bundle_vox.sh")
    workflow = read(ROOT / ".github/workflows/build.yml")
    assert 'const val bytes = 362850848L' in store
    assert 'm.len() == 362850848' in read(VOX / "translator.patch")
    digest = re.search(r'const val sha256 = "([a-f0-9]{64})"', store)[1]
    assert f"{digest}  $dir/vox.gguf" in bundle
    assert "libvoxnexus-mt.so" in read(VOX / "vox.cpp")
    assert "libggml-cpu-*.so" in read(VOX / "prepare.sh")
    assert "fetch llama " not in read(VOX / "prepare.sh")
    assert '"vox/model.gguf"' in read(VOX / "translator.patch")
    assert '"vox/model.part.gguf"' in store and '"model.part.gguf"' in read(VOX / "engine.rs")
    assert 'bundled_vox:' in workflow and 'default: false' in workflow.split('bundled_vox:')[1].split('build_type:')[0]
    assert 'if: inputs.bundled_vox' in workflow and '-PbundleVox=true' in workflow
    gradle = read(ROOT / "app/build.gradle.kts")
    assert 'findProperty("bundleVox") == "true"' in gradle
    assert '"BUNDLED_VOX", bundleVox.toString()' in gradle and 'BuildConfig.BUNDLED_VOX' in store
    assert "upstream/vox-bundle" in bundle and "upstream/vox-bundle" in gradle
    assert not list(ASSETS.rglob("*.gguf"))
    assert "VoxModel.languages" in read(APP / "ui/screens/LanguageAssetManagerScreen.kt")
    assert "voxLanguageCodes()" in store
    assert 'app/src/main/bindings/vox/prepare.sh' in workflow
    assert 'path = "vox/upstream/translator"' in read(NATIVE / "Cargo.toml")
    assert "index_v8.json" in read(APP / "CatalogRepository.kt")
    assert "index_v8.json" in read(APP / "FilePathManager.kt")
    lock = tomllib.loads(read(NATIVE / "Cargo.lock"))
    assert "slimt-sys" not in {pkg["name"] for pkg in lock["package"]}


def check_languages():
    index = json.loads(read(ASSETS / "index_v8.json"))
    packs = index["packs"]
    languages = index["languages"]
    assert index["formatVersion"] == 7
    catalog_base.validate_manifest(languages, packs)
    source = json.loads(read(ROOT / "catalog_sources/source_catalog.json"))
    assert source["formatVersion"] == index["formatVersion"]
    catalog_base.validate_manifest(source["languages"], source["packs"])
    assert source["languages"] == languages
    for key, pack in source["packs"].items():
        if pack.get("kind") != "adblock":
            assert key in packs and pack["feature"] == packs[key]["feature"], key
    for key, pack in packs.items():
        priorities = {}
        for item in pack["files"]:
            priority = priorities.setdefault(item["role"], item["priority"])
            assert priority == item["priority"], (key, item["installPath"])
    assert not any("translate" in l["assets"] for l in languages.values())
    vox = json.loads(read(VOX / "vox_languages.json"))
    assert len(vox) == len(set(vox.values())) == 33 and vox.keys() <= languages.keys()
    assert [vox[k] for k in ("zh", "zh_hant", "en", "id")] == ["zho_Hans", "zho_Hant", "eng_Latn", "ind_Latn"]
    assert not {"bs", "no"}.intersection(vox)
    for code, language in languages.items():
        assert code in vox or language["assets"] or language.get("tts"), code
    roots = []
    for code in ("zh", "en", "id"):
        assert not download_offline.root_pack_ids(index, code, set())
        extras = download_offline.root_pack_ids(index, code, {"asr", "dictionary", "tts"})
        assert {"tts", "dictionary", "ocr", "asr"} <= {packs[p]["feature"] for p in extras}
        roots.extend(extras)
    resolved = download_offline.expand_dependencies(packs, roots)
    for key in ("ocr-ppocr-detector", "ocr-ppocr-latin", "ocr-ppocr-cj"):
        assert resolved.count(key) == 1
    assert "ocr-ppocr-latin" in download_offline.expand_dependencies(packs, ["ocr-ppocr-cj"])
    assert not any(packs[p]["feature"] == "translation" for p in resolved)


def check_labels():
    def keys(locale):
        tree = ET.parse(MAIN / "res" / locale / "vox.xml")
        return {s.attrib["name"]: re.findall(r"%\d+\$[ds]", s.text) for s in tree.findall("string")}

    strings = keys("values")
    assert strings == keys("values-zh-rCN")
    used = set()
    for path in APP.rglob("*.kt"):
        used.update(re.findall(r"R\.string\.(vox_\w+)", read(path)))
    assert used == set(strings), used.symmetric_difference(strings)


if __name__ == "__main__":
    check_models()
    check_languages()
    check_labels()
    print("VoxNexus packaging, language coverage, shared resources, and UI strings OK")
