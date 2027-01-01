# Offline setup

VoxNexus runs on ARM64 devices with Android 9 or later. One model covers [33 languages and scripts](app/src/main/bindings/hy/vox_languages.json), including Chinese, English and Indonesian.

## Standard APK

1. If you already have `VoxNexus-MT-0.6B-Q4_0.gguf`, copy it to your phone. Otherwise sign in on the [official model page](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF), review the terms and download that file (362,850,848 bytes).
2. Choose at least two languages. Expand a language to customize its optional speech input, voice and dictionary resources.
3. Tap **Import model** and select the GGUF file. The app copies it, verifies its SHA-256 digest and runs a test translation before activation.
4. Once the selected resources have finished downloading, turn off networking and test both translation directions.

Updates reuse the installed model. If VoxNexus was installed but inactive, the app checks it and attempts activation. If only Hy-MT3 was installed, import VoxNexus first. In language management, **Remove old models** deletes only previous Hy-MT3 weights and partial downloads after confirmation. Language resources are preserved.

## Optional bundled APK

The manual GitHub Actions workflow defaults to a standard APK. Enable `bundled_vox` only when an embedded copy is requested. This requires the repository secret `HF_TOKEN` with access to the model. The workflow checks the download and includes the associated model notices. The bundled artifact has a `-bundled` suffix. Select languages and tap **Get started** to install from the APK.

## Optional language resources

To prepare these files on another computer, use Python 3.11 or later with `aria2c` on your PATH. Run from this checkout.

```sh
python download_offline.py zh en id --all --dry-run
python download_offline.py zh en id --all --output dev.davidv.translator
```

The script only downloads language resources. Use `--asr`, `--tts`, `--ocr` or `--dictionary` to limit the selection. It resolves shared dependencies from the [catalog](app/src/main/assets/index_v8.json). Run the same command to resume an interrupted transfer.

Enable external storage in advanced settings. Merge the resulting directory into `Documents/dev.davidv.translator/` on the device, preserving the directory structure. Reopen the app and follow the appropriate model installation steps above.
