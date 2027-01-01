from pathlib import Path
import time

import catalog_asr
import catalog_base
import catalog_doc_detect
import catalog_mirror
import catalog_ppocr
import catalog_tts


ADBLOCK_PACK_KIND = "adblock"

ADBLOCK_LISTS = {
    "easylist": {
        "url": "https://easylist.to/easylist/easylist.txt",
        "filename": "easylist.txt",
        "description": "EasyList — primary advertising filter list.",
    },
    "easyprivacy": {
        "url": "https://easylist.to/easylist/easyprivacy.txt",
        "filename": "easyprivacy.txt",
        "description": "EasyPrivacy — tracking and analytics filter list.",
    },
    "fanboy-annoyance": {
        "url": "https://easylist.to/easylist/fanboy-annoyance.txt",
        "filename": "fanboy-annoyance.txt",
        "description": "Fanboy's Annoyances — cookie banners, social widgets, sticky video.",
    },
    "ublock-filters": {
        "url": "https://ublockorigin.github.io/uAssets/filters/filters.txt",
        "filename": "ublock-filters.txt",
        "description": "uBlock Origin filters — cosmetic supplement to EasyList.",
    },
    "ublock-unbreak": {
        "url": "https://ublockorigin.github.io/uAssets/filters/unbreak.txt",
        "filename": "ublock-unbreak.txt",
        "description": "uBlock Origin unbreak — exceptions to fix sites broken by other lists.",
    },
    "adguard-mobile": {
        "url": "https://filters.adtidy.org/extension/ublock/filters/11.txt",
        "filename": "adguard-mobile.txt",
        "description": "AdGuard Mobile Ads — mobile-specific ad slots and tracker patterns.",
    },
}


def add_adblock_packs(catalog: dict) -> None:
    for list_id, info in sorted(ADBLOCK_LISTS.items()):
        catalog["packs"][f"support-adblock-{list_id}"] = {
            "feature": "support",
            "kind": ADBLOCK_PACK_KIND,
            "files": [
                {
                    "name": info["filename"],
                    "sizeBytes": 0,
                    "installPath": f"adblock/{info['filename']}",
                    "url": info["url"],
                    "role": "filterList",
                    "priority": 0,
                }
            ],
            "dependsOn": [],
            "metadata": {
                "listId": list_id,
                "description": info["description"],
            },
        }


DICTIONARY_BASE_URL = "https://offline-translator.davidv.dev/dictionaries"
DICT_VERSION = 1

LANGUAGE_NAMES = {
    "af": "Afrikaans",
    "ar": "Arabic",
    "az": "Azerbaijani",
    "be": "Belarusian",
    "bg": "Bulgarian",
    "bn": "Bengali",
    "bs": "Bosnian",
    "ca": "Catalan",
    "cs": "Czech",
    "da": "Danish",
    "de": "German",
    "el": "Greek",
    "en": "English",
    "es": "Spanish",
    "et": "Estonian",
    "eu": "Basque",
    "fa": "Persian",
    "fi": "Finnish",
    "fr": "French",
    "gl": "Galician",
    "gu": "Gujarati",
    "he": "Hebrew",
    "hi": "Hindi",
    "hr": "Croatian",
    "hu": "Hungarian",
    "id": "Indonesian",
    "is": "Icelandic",
    "it": "Italian",
    "ja": "Japanese",
    "ka": "Georgian",
    "kn": "Kannada",
    "ko": "Korean",
    "lt": "Lithuanian",
    "lv": "Latvian",
    "ml": "Malayalam",
    "mr": "Marathi",
    "ms": "Malay",
    "nb": "Norwegian Bokmal",
    "nl": "Dutch",
    "nn": "Norwegian Nynorsk",
    "no": "Norwegian",
    "pl": "Polish",
    "pt": "Portuguese",
    "ro": "Romanian",
    "ru": "Russian",
    "sk": "Slovak",
    "sl": "Slovenian",
    "sq": "Albanian",
    "sr": "Serbian",
    "sv": "Swedish",
    "sw": "Swahili",
    "ta": "Tamil",
    "te": "Telugu",
    "th": "Thai",
    "tl": "Tagalog",
    "tr": "Turkish",
    "ug": "Uyghur",
    "uk": "Ukrainian",
    "ur": "Urdu",
    "vi": "Vietnamese",
    "zh": "Chinese (简体)",
    "zh_hant": "Chinese (繁體)",
}


SHORT_DISPLAY_NAMES = {
    "zh": "简体",
    "zh_hant": "繁體",
    "nb": "Bokmal",
    "nn": "Nynorsk",
}

LANGUAGE_SCRIPTS = {
    "af": "Latn",
    "ar": "Arab",
    "az": "Latn",
    "be": "Cyrl",
    "bg": "Cyrl",
    "bn": "Beng",
    "bs": "Latn",
    "ca": "Latn",
    "cs": "Latn",
    "da": "Latn",
    "de": "Latn",
    "el": "Grek",
    "en": "Latn",
    "es": "Latn",
    "et": "Latn",
    "eu": "Latn",
    "fa": "Arab",
    "fi": "Latn",
    "fr": "Latn",
    "gl": "Latn",
    "gu": "Gujr",
    "he": "Hebr",
    "hi": "Deva",
    "hr": "Latn",
    "hu": "Latn",
    "id": "Latn",
    "is": "Latn",
    "it": "Latn",
    "ja": "Jpan",
    "ka": "Geor",
    "kn": "Knda",
    "ko": "Hang",
    "lt": "Latn",
    "lv": "Latn",
    "ml": "Mlym",
    "mr": "Deva",
    "ms": "Latn",
    "nb": "Latn",
    "nl": "Latn",
    "nn": "Latn",
    "no": "Latn",
    "pl": "Latn",
    "pt": "Latn",
    "ro": "Latn",
    "ru": "Cyrl",
    "sk": "Latn",
    "sl": "Latn",
    "sq": "Latn",
    "sr": "Cyrl",
    "sv": "Latn",
    "sw": "Latn",
    "ta": "Taml",
    "te": "Telu",
    "th": "Thai",
    "tl": "Latn",
    "tr": "Latn",
    "ug": "Arab",
    "uk": "Cyrl",
    "ur": "Arab",
    "vi": "Latn",
    "zh": "Hans",
    "zh_hant": "Hant",
}

MODEL_TYPE_PRIORITY = {
    "tiny": 1,
    "base": 2,
    "base-memory": 3,
}

RELEASE_STATUS_PRIORITY = {
    "Release Android": 4,
    "Release": 3,
    "Release Desktop": 2,
    "Nightly": 1,
}

MANIFEST_FILE_TYPES = {
    "model": "model",
    "lexicalShortlist": "lex",
    "vocab": "vocab",
    "srcVocab": "srcVocab",
    "trgVocab": "tgtVocab",
}

DICTIONARY_CODE_OVERRIDES = {
    "zh_hant": "zh",
    "bs": "hr",
    "sr": "hr",
}

EXTRA_FILES = {
    "ja": ["mucab.bin"],
}

def select_best_entry(entries: list[dict]) -> dict:
    def rank(entry: dict) -> tuple[int, int]:
        release = RELEASE_STATUS_PRIORITY.get(entry.get("releaseStatus"), 0)
        architecture = MODEL_TYPE_PRIORITY.get(entry.get("architecture", ""), 0)
        return (release, architecture)

    return max(entries, key=rank)


def build_language_index(
    *,
    dictionary_base_url: str = DICTIONARY_BASE_URL,
    dictionary_version: int = DICT_VERSION,
) -> dict:
    languages = []
    for lang_code in sorted(LANGUAGE_NAMES):
        if lang_code not in LANGUAGE_NAMES or lang_code not in LANGUAGE_SCRIPTS:
            continue

        languages.append(
            {
                "code": lang_code,
                "name": LANGUAGE_NAMES[lang_code],
                "shortName": SHORT_DISPLAY_NAMES.get(lang_code, LANGUAGE_NAMES[lang_code]),
                "script": LANGUAGE_SCRIPTS[lang_code],
                "dictionaryCode": DICTIONARY_CODE_OVERRIDES.get(lang_code, lang_code),
                "extraFiles": EXTRA_FILES.get(lang_code, []),
            }
        )

    return {
        "version": 1,
        "updatedAt": int(time.time()),
        "dictionaryBaseUrl": dictionary_base_url.rstrip("/"),
        "dictionaryVersion": int(dictionary_version),
        "languages": languages,
    }


def build_source_catalog(
    *,
    dictionary_index: dict,
    voices: dict,
    piper_base_url: str = catalog_tts.PIPER_BASE_URL,
    tts_base_url: str = catalog_tts.TTS_BASE_URL,
    tts_version: int = catalog_tts.TTS_VERSION,
    espeak_core_zip_size: int = 0,
) -> dict:
    language_index = build_language_index(
        dictionary_version=dictionary_index["version"],
    )
    base_catalog = catalog_base.convert_v1_to_v2(language_index, dictionary_index)
    catalog = catalog_tts.merge_tts(
        base_catalog=base_catalog,
        voices=voices,
        piper_base_url=piper_base_url,
        tts_base_url=tts_base_url,
        tts_version=tts_version,
        espeak_core_zip_size=espeak_core_zip_size,
    )
    add_adblock_packs(catalog)
    catalog_doc_detect.add_doc_detect_pack(catalog)
    catalog_ppocr.add_ppocr_packs(catalog)
    catalog_asr.add_asr_packs(catalog)
    # Add text-only variants after resolving the existing auxiliary resources.
    prompts = catalog_base.load_json(Path(__file__).parent / "app/src/main/bindings/hy/languages.json")
    scripts = {
        "km": "Khmr",
        "my": "Mymr",
        "bo": "Tibt",
        "kk": "Arab",
        "mn": "Mong",
        "yue": "Hant",
        "mk": "Cyrl",
        "ga": "Latn",
        "gd": "Latn",
        "cy": "Latn",
        "lb": "Latn",
        "mt": "Latn",
        "eo": "Latn",
        "yi": "Hebr",
        "hy": "Armn",
        "uz": "Latn",
        "ky": "Cyrl",
        "tk": "Latn",
        "tg": "Cyrl",
        "tt": "Cyrl",
        "ba": "Cyrl",
        "ku": "Latn",
        "ckb": "Arab",
        "ps": "Arab",
        "ne": "Deva",
        "si": "Sinh",
        "pa": "Guru",
        "sd": "Arab",
        "as": "Beng",
        "or": "Orya",
        "sa": "Deva",
        "lo": "Lao",
        "jv": "Latn",
        "su": "Latn",
        "ceb": "Latn",
        "war": "Latn",
        "am": "Ethi",
        "so": "Latn",
        "mg": "Latn",
        "ht": "Latn",
        "kk-Cyrl": "Cyrl",
        "mn-Cyrl": "Cyrl"
}
    for code, name in prompts.items():
        if code not in catalog["languages"]:
            catalog["languages"][code] = {
                "meta": {"code": code, "name": name, "shortName": name, "script": scripts[code]},
                "assets": {},
            }
    catalog_mirror.apply_mirror_paths(catalog)
    catalog.setdefault("sources", {})
    catalog["sources"].update(
        {
            "dictionaryIndexVersion": int(dictionary_index["version"]),
            "piperVoiceCount": len(voices),
        }
    )
    return catalog
