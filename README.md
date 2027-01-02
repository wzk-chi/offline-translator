<h1><center>Translator</center></h1>

[![Translation status](https://hosted.weblate.org/widget/offline-translator/offline-translator/language-badge.svg?threshold=0)](https://hosted.weblate.org/engage/offline-translator/)

An Android translator app that performs translation of text, documents, voice and images completely offline using on-device models.

Supports automatic language detection and transliteration for non-latin scripts. There's also a built-in word dictionary.

[<img src="https://f-droid.org/badge/get-it-on.png" alt="Get it on F-Droid"
    height="80">](https://f-droid.org/packages/dev.davidv.translator)

This project is hosted on [GitHub](https://github.com/DavidVentura/offline-translator) and mirrored to [Codeberg](https://codeberg.org/davidv/offline-translator).


## How It Works

On an ARM64 device running Android 9 or later, choose at least two languages and import the shared VoxNexus model once. The standard APK keeps the model separate so app updates stay small. See [offline setup](OFFLINE_SETUP.md) for the file and installation steps.

Voice input, speech and dictionaries are optional. Language downloads include shared image recognition files when available. You can add these resources later.

## Screenshots

[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/03_transliteration.png" width="200px">](fastlane/metadata/android/en-US/images/phoneScreenshots/03_transliteration.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02_image_translation.png" width="200px">](fastlane/metadata/android/en-US/images/phoneScreenshots/02_image_translation.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/05_language_packs.png" width="200px">](fastlane/metadata/android/en-US/images/phoneScreenshots/05_language_packs.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/07_dictionary.png" width="200px">](fastlane/metadata/android/en-US/images/phoneScreenshots/07_dictionary.png)

https://github.com/user-attachments/assets/bf774a4f-3d58-49b7-b4e2-cb30eb395b39

## Supported languages

The [text language map](app/src/main/bindings/vox/vox_languages.json) lists 33 languages and script variants. The [resource catalog](app/src/main/assets/index_v8.json) also retains existing dictionary and voice entries. Availability varies by language. Device and translation quality testing is pending.

## Tech

- Translation uses [VoxNexus-MT-0.6B-Q4_0](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF) with the [VoxNexus Android runtime](https://github.com/VoxNexusAI/voxnexus-mt.cpp).
- OCR models are [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR)
- Automatic language detection is done via [cld2](https://github.com/CLD2Owners/cld2)
- Dictionary is based on data from Wiktionary, exported by [Kaikki](https://kaikki.org/)
  - For Japanese specifically, there's a second "word dictionary" (Mecab) for transliterating Kanji
- TTS uses [Piper](https://github.com/OHF-Voice/piper1-gpl), [Coqui](https://github.com/coqui-ai/tts), [Kokoro](https://github.com/hexgrad/kokoro), [MMS](https://huggingface.co/facebook/mms-tts), [Sherpa ONNX](https://github.com/k2-fsa/sherpa-onnx), [Mimic3](https://github.com/MycroftAI/mimic3) voices
- ASR/STT uses [TinyASR](https://github.com/dkaraush/tinyasr)
- PDF surgery uses [mupdf](https://github.com/ArtifexSoftware/mupdf) and [lopdf](https://github.com/J-F-Liu/lopdf)
- Inference engines are:
  - Translation runtime uses [llama.cpp](https://github.com/ggml-org/llama.cpp) on 64-bit Android.
  - Paddle OCR, TTS, document alignment: [MNN](https://github.com/alibaba/MNN/)

## Features & How to Use

| Feature | How to trigger |
|---|---|
| Translate text | Share text from any app, or type directly |
| Translate text (mini popup) | Long-press text on any app → tap "Translate" in the copy/share bar |
| Translate a URL | Share a link from any app |
| Translate an image | Share an image from any app |
| Translate a document | Open the documents tab inside the app |
| Dictionary lookup | Long-press a word inside the app |
| Change TTS voice / speed | Long-press the play button |

#### For developers

This app exposes an API (see `ITranslationService.aidl`) that other apps can use to request translations.


## Manual offline setup

If you want to use this app on a device with no internet access, you can put the language files on `Documents/dev.davidv.translator`. Check
`OFFLINE_SETUP.md` for details.

### Verification info

SHA-256 hash of signing certificate: `2B:38:06:E7:45:D8:09:01:8A:51:BE:58:D0:63:5F:FC:74:CC:97:33:43:94:07:AB:1E:D0:42:4A:4D:B3:E1:FB`

## Funding

<img src="https://nlnet.nl/logo/banner.svg" width="200px">

This project was funded through the [NGI Mobifree Fund](https://nlnet.nl/mobifree), a fund established by [NLnet](https://nlnet.nl).

---

If you want, you can help pay for the CDN costs:

<a href="https://liberapay.com/DavidV/donate"><img alt="Donate using Liberapay" src="https://liberapay.com/assets/widgets/donate.svg"></a>

## Building and releasing

Run the [manual GitHub Actions workflow](.github/workflows/build.yml) for ARM64 builds. Select `release` for a release APK. The standard APK omits weights. Enable `bundled_vox` only for a requested embedded copy. For both variants, run the workflow twice using the same commit and signing key. The embedded artifact has a `-bundled` suffix.

Before publishing, update the version and changelog, check the signing certificate and verify that the APK installs over the previous release. Keep the existing ARM64 version code offset for upgrades.
