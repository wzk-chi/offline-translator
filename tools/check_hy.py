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
HY = NATIVE / "hy"
APP = MAIN / "java/dev/davidv/translator"


def read(path):
    return path.read_text(encoding="utf-8")


def check_models():
    models = json.loads(read(ASSETS / "hy_models.json"))
    assert list(models) == ["vox", "compact", "light", "balanced", "quality"]
    assert models["compact"]["url"].endswith("/Hy-MT3-1.8B-2bit.gguf")
    assert "q2_0c.patch" in read(HY / "prepare.sh")
    assert "GGML_TYPE_Q2_0C   = 45" in read(HY / "q2_0c.patch")
    for key, spec in models.items():
        assert f'"{key}" =>' in read(HY / "engine.rs")
        if key == "vox":
            assert "url" not in spec and spec["page"].endswith("/VoxNexus-MT-0.6B-GGUF")
            assert re.fullmatch(r"[a-f0-9]{40}", spec["lfsPointerOid"])
            assert "libvoxnexus-mt.so" in read(HY / "vox.cpp")
            assert "libggml-cpu-*.so" in read(HY / "prepare.sh")
        else:
            assert re.fullmatch(r"https://huggingface.co/[^/]+/Hy-MT3-1[.]8B(?:-2bit)?-GGUF/resolve/[a-f0-9]{40}/[^/]+\.gguf", spec["url"])
            assert re.fullmatch(r"[a-f0-9]{64}", spec["sha256"])
        assert f'"{key}" => {spec["sizeBytes"]},' in read(HY / "translator.patch")
        assert re.search(f'"{key}", .*{spec["sizeBytes"]}L', read(APP / "HyModel.kt"))
    assert len({model["sha256"] for model in models.values() if "sha256" in model}) == 4
    assert 'app/src/main/bindings/hy/prepare.sh' in read(ROOT / ".github/workflows/build.yml")
    assert 'path = "hy/upstream/translator"' in read(NATIVE / "Cargo.toml")
    assert "index_v8.json" in read(APP / "CatalogRepository.kt")
    assert "index_v8.json" in read(APP / "FilePathManager.kt")
    assert not (ASSETS / "index_v7.json").exists()
    assert "HyModel.Compact" in read(APP / "ui/screens/HySetup.kt")
    lock = tomllib.loads(read(NATIVE / "Cargo.lock"))
    assert "slimt-sys" not in {pkg["name"] for pkg in lock["package"]}


def check_languages():
    index = json.loads(read(ASSETS / "index_v8.json"))
    packs = index["packs"]
    languages = index["languages"]
    assert index["formatVersion"] == 7
    catalog_base.validate_manifest(languages, packs)
    assert not any("translate" in l["assets"] for l in languages.values())
    prompts = json.loads(read(HY / "languages.json"))
    assert len(prompts) == 102 and prompts.keys() <= languages.keys()
    assert {"zh", "zh_hant", "id", "en"} <= prompts.keys()
    vox = json.loads(read(HY / "vox_languages.json"))
    assert len(vox) == len(set(vox.values())) == 33 and vox.keys() <= prompts.keys()
    assert [vox[k] for k in ("zh", "zh_hant", "en", "id")] == ["zho_Hans", "zho_Hant", "eng_Latn", "ind_Latn"]
    assert not {"bs", "no"}.intersection(prompts)
    retired = set(read(ASSETS / "legacy_translation_files.txt").splitlines())
    assert retired and all(path.startswith("bin/") and ".." not in path for path in retired)
    assert not retired.intersection(f["installPath"] for p in packs.values() for f in p["files"])
    roots = []
    for code in ("zh", "en", "id"):
        assert not download_offline.root_pack_ids(index, code, {"translation"})
        extras = download_offline.root_pack_ids(index, code, {"translation", "asr", "dictionary", "tts"})
        assert {"tts", "dictionary", "ocr", "asr"} <= {packs[p]["feature"] for p in extras}
        roots.extend(extras)
    resolved = download_offline.expand_dependencies(packs, roots)
    for key in ("ocr-ppocr-detector", "ocr-ppocr-latin", "ocr-ppocr-cj"):
        assert resolved.count(key) == 1
    assert "ocr-ppocr-latin" in download_offline.expand_dependencies(packs, ["ocr-ppocr-cj"])
    assert not any(packs[p]["feature"] == "translation" for p in resolved)


def check_labels():
    def keys(locale):
        tree = ET.parse(MAIN / "res" / locale / "hy.xml")
        return {s.attrib["name"]: re.findall(r"%\d+\$[ds]", s.text) for s in tree.findall("string")}

    strings = keys("values")
    assert strings == keys("values-zh-rCN")
    used = set()
    for path in APP.rglob("*.kt"):
        used.update(re.findall(r"R\.string\.(hy_\w+)", read(path)))
    assert used == set(strings), used.symmetric_difference(strings)


if __name__ == "__main__":
    check_models()
    check_languages()
    check_labels()
    print("Hy-MT3 and VoxNexus manifests, language coverage, shared resources, migration and UI strings OK")
