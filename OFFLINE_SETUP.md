# Offline setup

The app keeps installed translation models when switching. Choose a model in language management to activate it or remove just that model. Only one model runs at a time. Switching between installed models needs no network connection.

## VoxNexus

On ARM64 devices with Android 9 or later, select VoxNexus. Sign in on the [official model page](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF), review the terms and obtain `VoxNexus-MT-0.6B-Q4_0.gguf` (362,850,848 bytes). Use **Import model** to select the file. The app copies it into local storage, verifies it against the published Git LFS pointer and runs a test translation before activating it. The APK includes the [inference library](https://github.com/VoxNexusAI/voxnexus-mt.cpp/releases/tag/v0.1.3). Model weights are supplied separately.

VoxNexus supports [33 languages and scripts](app/src/main/bindings/hy/vox_languages.json), including Chinese, English and Indonesian. Switch back to Hy-MT3 for additional languages and alternative translations.

## Hy-MT3 and optional language resources

To prepare these files on a different computer, install Python 3.11 or later and put `aria2c` on your PATH. Run from this checkout.

```sh
python download_offline.py zh en id --all --model compact --dry-run
python download_offline.py zh en id --all --model compact --output dev.davidv.translator
```

Choose `compact` (default, AngelSlim 2-bit), `light`, `balanced`, or `quality`. The weights are downloaded once for all languages. The script verifies the SHA-256 digest from [the model manifest](app/src/main/assets/hy_models.json). It leaves the model as a hash-named file ending in `.part` until the app verifies it and runs a test translation on the device.

Without `--all`, the default is text only. Add `--asr` for speech input, `--tts` for the default voice, or `--dictionary` for dictionaries. Selected features include the applicable recognition resources. The [bundled catalog](app/src/main/assets/index_v8.json) defines which languages have each feature. Use `--dry-run` to list files without downloading them.

1. In the app, enable external storage in advanced settings.
2. Merge the resulting directory into `Documents/dev.davidv.translator/` on the device. Preserve the directory structure, including `hy-mt3/`. Leave any existing `active` file intact.
3. Reopen the app, select the same model tier and your initial languages. Confirm the download. The app reuses the staged weights and installed language files, then tries a short translation before activating the model.
4. With networking off, translate a sentence in each direction. Verify microphone, speech and dictionary separately for the languages you selected.

Translation needs a 64-bit Android process. A failed switch keeps the previous model active. If the transfer was interrupted, rerun the same command to resume it.
