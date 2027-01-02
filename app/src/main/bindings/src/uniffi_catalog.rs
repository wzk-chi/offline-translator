use std::num::NonZeroU32;
use std::sync::Arc;

use thiserror::Error;
use translator::{
    CatalogSnapshot, Feature, FsPackInstallChecker, TranslatorError, TranslatorErrorKind,
    TranslatorSession, language_rows_in_snapshot,
};

#[derive(Debug, Error, uniffi::Error)]
pub enum CatalogOpenError {
    #[error("failed to parse any catalog")]
    ParseFailed,
    #[error("failed to read the CPU topology: {reason}")]
    CpuTopology { reason: String },
}

#[derive(Debug, Error, uniffi::Error)]
pub enum CatalogError {
    #[error("{reason}")]
    MissingAsset { reason: String },
    #[error("{reason}")]
    Other { reason: String },
    /// User-initiated cancel. The Kotlin side should treat this as a
    /// silent stop, not as a translation failure.
    #[error("cancelled")]
    Cancelled,
}

impl From<TranslatorError> for CatalogError {
    fn from(err: TranslatorError) -> Self {
        match err.kind {
            TranslatorErrorKind::MissingAsset => Self::MissingAsset {
                reason: err.message,
            },
            _ => Self::Other {
                reason: err.message,
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum DocumentProgressEvent {
    Preparing,
    /// PDF-only: emitted once after inventory, before any pass starts.
    /// Lets the UI render three labelled progress lines (text / images /
    /// raster pages) with their image/raster totals up-front, instead of
    /// one bar that resets when each phase ends. The text bar is driven by
    /// `TranslatingText`, the image bar by `TranslatingImages`, the raster
    /// bar by `TranslatingRasterPages`.
    /// `raster_pages` is an upper bound; the raster pass refines it once the
    /// image pass has narrowed the actual set, by reporting the smaller
    /// `total` in its ticks.
    PdfPlan {
        text_pages: u32,
        image_xobjects: u32,
        raster_pages: u32,
    },
    /// Text-translation progress as a smooth completion fraction in
    /// `[0.0, 1.0]` (source-length weighted). Used for every text path
    /// (txt/odt/epub and the PDF text pass) — the per-paragraph/page counts it
    /// replaced were interpolated estimates, not real positions, so a fraction
    /// is the honest representation.
    TranslatingText { fraction: f32 },
    /// Image-XObject OCR+translation pass: real, in-order item counts.
    TranslatingImages { current: u32, total: u32 },
    /// Page-raster overlay OCR+translation pass: real, in-order item counts.
    TranslatingRasterPages { current: u32, total: u32 },
    Writing,
}

/// Caller-chosen layout for `.txt` translation. `wrap` of `0` (or absent)
/// means "do not re-wrap"; any positive value is the output column width.
/// Ignored for non-txt documents.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum TxtLayout {
    Preserve,
    Reflow { wrap: Option<u32> },
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum PdfImages {
    Skip,
    Translate { max_image_size: u32 },
}

impl From<PdfImages> for translator::document::PdfImages {
    fn from(value: PdfImages) -> Self {
        match value {
            PdfImages::Skip => Self::Skip,
            PdfImages::Translate { max_image_size } => Self::Translate { max_image_size },
        }
    }
}

impl From<TxtLayout> for translator::txt::TxtLayout {
    fn from(value: TxtLayout) -> Self {
        match value {
            TxtLayout::Preserve => Self::Preserve,
            TxtLayout::Reflow { wrap } => Self::Reflow {
                wrap: wrap.and_then(NonZeroU32::new),
            },
        }
    }
}

#[uniffi::export(with_foreign)]
pub trait DocumentProgressSink: Send + Sync {
    fn on_progress(&self, event: DocumentProgressEvent);
    fn is_cancelled(&self) -> bool;
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum InferenceCpuProbe {
    /// Billions of int8 multiply-adds per second over every inference thread.
    Measured { giga_macs_per_second: f64 },
    NoDotProduct,
    OtherArchitecture,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CpuCores {
    pub performance: u32,
    pub total: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionaryGlossRecord {
    pub gloss_lines: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionarySenseRecord {
    pub pos: String,
    pub glosses: Vec<DictionaryGlossRecord>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionaryWordEntryRecord {
    pub senses: Vec<DictionarySenseRecord>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionaryWordRecord {
    pub word: String,
    pub tag: i32,
    pub entries: Vec<DictionaryWordEntryRecord>,
    pub sounds: Option<String>,
    pub hyphenations: Vec<String>,
    pub redirects: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CatalogFileRecord {
    pub name: String,
    pub size_bytes: u64,
    pub install_path: String,
    pub url: String,
}

impl From<translator::catalog::AssetFileV2> for CatalogFileRecord {
    fn from(file: translator::catalog::AssetFileV2) -> Self {
        Self {
            name: file.name,
            size_bytes: file.size_bytes,
            install_path: file.install_path,
            url: file.url,
        }
    }
}

#[cfg(feature = "dictionary")]
fn map_dictionary_word(word: translator::tarkka::WordWithTaggedEntries) -> DictionaryWordRecord {
    DictionaryWordRecord {
        word: word.word,
        tag: word.tag as i32,
        entries: word
            .entries
            .into_iter()
            .map(|entry| DictionaryWordEntryRecord {
                senses: entry
                    .senses
                    .into_iter()
                    .map(|sense| DictionarySenseRecord {
                        pos: sense.pos.to_string(),
                        glosses: sense
                            .glosses
                            .into_iter()
                            .map(|gloss| DictionaryGlossRecord {
                                gloss_lines: gloss.gloss_lines,
                            })
                            .collect(),
                    })
                    .collect(),
            })
            .collect(),
        sounds: word.sounds,
        hyphenations: word.hyphenations,
        redirects: word.redirects,
    }
}


#[derive(uniffi::Record)]
pub struct RetranslateResult {
    pub plan: translator::PreparedImageOverlay,
    pub words: Vec<translator::ocr::PositionedWord>,
}

// Only the erased background survives recognition. Keep contours and detector images
// native between the two stages so the UI only receives the boxes it draws.
enum OcrPixels {
    Source(Vec<u8>),
    #[cfg(feature = "ppocr")]
    Detected {
        source: Vec<u8>,
        still: translator::live_frame::StillImage,
        boxes: Vec<translator::DetectedTextBox>,
    },
    Erased(Vec<u8>),
}

#[derive(uniffi::Object)]
pub struct OcrImage {
    width: u32,
    height: u32,
    pixels: std::sync::Mutex<OcrPixels>,
}

#[cfg(feature = "image-render")]
impl OcrImage {
    fn render(
        &self,
        plan: &mut translator::PreparedImageOverlay,
        language: String,
        min_font_size_px: f32,
        dst_addr: u64,
    ) -> Result<Vec<translator::ocr::PositionedWord>, CatalogError> {
        use translator::image_render::{RenderOptions, render_overlay};

        if dst_addr == 0 || (plan.width, plan.height) != (self.width, self.height) {
            return Err(CatalogError::Other {
                reason: "Invalid overlay destination".into(),
            });
        }
        let mut pixels = self.pixels.lock().expect("ocr pixels lock");
        let OcrPixels::Erased(background) = &mut *pixels else {
            return Err(CatalogError::Other {
                reason: "Render requires completed OCR".into(),
            });
        };
        let opts = RenderOptions {
            language,
            min_font_size_px,
        };
        let provider = crate::android_font_provider::AndroidFontProvider;
        // The renderer copies its canvas once. Lend it the cached input and restore
        // the metadata-only plan before propagating any render error.
        std::mem::swap(&mut plan.rgba_bytes, background);
        let result = render_overlay(plan, &provider, &opts);
        std::mem::swap(&mut plan.rgba_bytes, background);
        let rendered = result.map_err(|e| CatalogError::Other {
            reason: e.to_string(),
        })?;
        let len = self.width as usize * self.height as usize * 4;
        // SAFETY: Kotlin holds a locked ARGB_8888 bitmap matching the plan dimensions.
        let dst = unsafe { std::slice::from_raw_parts_mut(dst_addr as *mut u8, len) };
        dst.copy_from_slice(&rendered.rgba_bytes);
        Ok(rendered.translated_words)
    }
}

#[uniffi::export]
impl OcrImage {
    /// Copy the pixels at `pixels_addr` (a locked `ARGB_8888` bitmap, `width*height*4` bytes,
    /// from [`NativeBitmap.lockPixels`]) into an owned buffer. The caller may unlock immediately.
    #[uniffi::constructor]
    fn from_pixels(pixels_addr: u64, width: u32, height: u32) -> Arc<Self> {
        let len = (width as usize) * (height as usize) * 4;
        let source = unsafe { std::slice::from_raw_parts(pixels_addr as *const u8, len) }.to_vec();
        Arc::new(OcrImage {
            width,
            height,
            pixels: std::sync::Mutex::new(OcrPixels::Source(source)),
        })
    }

    #[cfg(feature = "ppocr")]
    fn detect(
        &self,
        catalog: Arc<CatalogHandle>,
        max_image_size: u32,
    ) -> Result<Vec<translator::ocr::OrientedRect>, CatalogError> {
        let mut pixels = self.pixels.lock().expect("ocr pixels lock");
        let OcrPixels::Source(source) = &mut *pixels else {
            return Err(CatalogError::Other {
                reason: "Image already detected".into(),
            });
        };
        let still = catalog
            .session
            .build_still_image(source, self.width, self.height, max_image_size)
            .map_err(CatalogError::from)?;
        let boxes = catalog
            .session
            .detect_boxes_from_still(&still, self.width, self.height)
            .map_err(CatalogError::from)?;
        let regions = boxes.iter().map(|b| b.oriented_box).collect();
        let source = std::mem::take(source);
        *pixels = OcrPixels::Detected {
            source,
            still,
            boxes,
        };
        Ok(regions)
    }

    #[cfg(feature = "ppocr")]
    #[allow(clippy::too_many_arguments)]
    fn ocr(
        &self,
        catalog: Arc<CatalogHandle>,
        source_selection: translator::OcrSourceSelection,
        target_code: String,
        min_confidence: u32,
        reading_order: Option<translator::ReadingOrder>,
        background_mode: translator::BackgroundMode,
        request: Arc<VoxRequest>,
    ) -> Result<translator::RecognizedImageOverlay, CatalogError> {
        request.ensure_active()?;
        let mut pixels = self.pixels.lock().expect("ocr pixels lock");
        let OcrPixels::Detected {
            source,
            still,
            boxes,
        } = &mut *pixels
        else {
            return Err(CatalogError::Other {
                reason: "OCR requires detected text".into(),
            });
        };
        let mut recognized = translator::bergamot::with_image_request(request.cancelled.clone(), || {
            catalog
                .session
                .translate_from_still(
                    still,
                    source,
                    self.width,
                    self.height,
                    source_selection,
                    &target_code,
                    min_confidence,
                    reading_order,
                    background_mode,
                    Some(std::mem::take(boxes)),
                )
                .map_err(CatalogError::from)
        })?;
        request.ensure_active()?;
        *pixels = OcrPixels::Erased(std::mem::take(&mut recognized.overlay.rgba_bytes));
        Ok(recognized)
    }

    #[cfg(feature = "image-render")]
    fn render_into(
        &self,
        plan: translator::PreparedImageOverlay,
        language: String,
        min_font_size_px: f32,
        dst_addr: u64,
    ) -> Result<Vec<translator::ocr::PositionedWord>, CatalogError> {
        let mut plan = plan;
        self.render(&mut plan, language, min_font_size_px, dst_addr)
    }

    /// Re-translate the cached OCR result to a new language and compose it into `dst`, reusing
    /// the cached erased background — no re-OCR, and the erased image never crosses the FFI.
    #[cfg(feature = "image-render")]
    fn retranslate_into(
        &self,
        catalog: Arc<CatalogHandle>,
        plan: translator::PreparedImageOverlay,
        source_code: String,
        target_code: String,
        min_font_size_px: f32,
        dst_addr: u64,
        request: Arc<VoxRequest>,
    ) -> Result<RetranslateResult, CatalogError> {
        request.ensure_active()?;
        let mut retranslated = translator::bergamot::with_image_request(request.cancelled.clone(), || {
            catalog
                .session
                .retranslate_prepared_overlay(plan, &source_code, &target_code)
                .map_err(CatalogError::from)
        })?;
        request.ensure_active()?;
        let words = self.render(&mut retranslated, target_code, min_font_size_px, dst_addr)?;
        Ok(RetranslateResult {
            plan: retranslated,
            words,
        })
    }
}

impl From<translator::document::DocumentProgress> for DocumentProgressEvent {
    fn from(progress: translator::document::DocumentProgress) -> Self {
        use translator::document::DocumentProgress as P;
        match progress {
            P::Preparing => Self::Preparing,
            P::PdfPlan {
                text_pages,
                image_xobjects,
                raster_pages,
            } => Self::PdfPlan {
                text_pages,
                image_xobjects,
                raster_pages,
            },
            P::TranslatingText { fraction } => Self::TranslatingText { fraction },
            P::TranslatingImages { current, total } => Self::TranslatingImages { current, total },
            P::TranslatingRasterPages { current, total } => {
                Self::TranslatingRasterPages { current, total }
            }
            P::Writing => Self::Writing,
        }
    }
}

impl From<translator::document::DocumentError> for CatalogError {
    fn from(error: translator::document::DocumentError) -> Self {
        match error {
            translator::document::DocumentError::Cancelled => Self::Cancelled,
            translator::document::DocumentError::Other(reason) => Self::Other { reason },
        }
    }
}

#[derive(uniffi::Object)]
pub struct PackInstallation(translator::Installation);

#[uniffi::export]
impl PackInstallation {
    fn stage_target(
        &self,
        task: translator::DownloadTask,
    ) -> Result<translator::StageTarget, translator::InstallError> {
        self.0.stage_target(&task)
    }

    fn mark_staged(&self, task: translator::DownloadTask) -> Result<(), translator::InstallError> {
        self.0.mark_staged(&task)
    }
}

#[derive(uniffi::Object)]
pub struct CatalogHandle {
    pub(crate) session: Arc<TranslatorSession>,
}

impl CatalogHandle {
    fn snapshot(&self) -> Arc<CatalogSnapshot> {
        self.session.snapshot()
    }
}

#[uniffi::export]
impl CatalogHandle {
    #[uniffi::constructor]
    fn open(
        bundled_json: String,
        disk_json: Option<String>,
        base_dir: String,
    ) -> Result<Arc<Self>, CatalogOpenError> {
        crate::init_logging();
        let checker = FsPackInstallChecker::new(&base_dir);
        let cpu = translator::cpu::read_cpu_topology().map_err(|err| {
            CatalogOpenError::CpuTopology {
                reason: err.to_string(),
            }
        })?;
        log::info!("cpu topology: {cpu}");
        let session = TranslatorSession::open(
            &bundled_json,
            disk_json.as_deref(),
            base_dir,
            &checker,
            cpu,
        )
        .map_err(|_| CatalogOpenError::ParseFailed)?;
        Ok(Arc::new(CatalogHandle {
            session: Arc::new(session),
        }))
    }

    fn replace_catalog(
        &self,
        bundled_json: String,
        disk_json: Option<String>,
        base_dir: String,
    ) -> Result<(), CatalogOpenError> {
        self.session
            .replace_catalog(&bundled_json, disk_json.as_deref(), base_dir)
            .map_err(|_| CatalogOpenError::ParseFailed)
    }

    fn refresh(&self) {
        self.session.refresh_snapshot();
    }

    fn apply_delete_plan(&self, plan: translator::DeletePlan) {
        self.session.apply_delete_plan(&plan);
    }

    fn begin_install(
        &self,
        plan: translator::DownloadPlan,
    ) -> Result<Arc<PackInstallation>, translator::InstallError> {
        Ok(Arc::new(PackInstallation(self.session.begin_install(plan)?)))
    }

    fn commit_install(
        &self,
        installation: Arc<PackInstallation>,
    ) -> Result<(), translator::InstallError> {
        self.session.commit_install(&installation.0)
    }

    fn discard_abandoned_installs(&self) -> Result<(), translator::InstallError> {
        self.session.discard_abandoned_installs()
    }

    fn base_dir(&self) -> String {
        self.snapshot().base_dir.clone()
    }

    fn language_rows(&self) -> Vec<translator::LanguageAvailabilityRow> {
        language_rows_in_snapshot(&self.snapshot())
    }

    fn dictionary_info(&self, dictionary_code: String) -> Option<translator::DictionaryInfo> {
        self.snapshot()
            .catalog
            .dictionary_info(&translator::DictionaryCode::from(dictionary_code))
    }

    fn support_files_by_kind(&self, support_kind: String) -> Vec<CatalogFileRecord> {
        self.snapshot()
            .catalog
            .support_files_by_kind(&support_kind)
            .into_iter()
            .map(Into::into)
            .collect()
    }

    fn lookup_dictionary(
        &self,
        language_code: String,
        word: String,
    ) -> Result<Option<DictionaryWordRecord>, CatalogError> {
        #[cfg(not(feature = "dictionary"))]
        {
            let _ = (language_code, word);
            return Ok(None);
        }

        #[cfg(feature = "dictionary")]
        {
            self.session
                .lookup_dictionary(&language_code, &word)
                .map(|opt| opt.map(map_dictionary_word))
                .map_err(CatalogError::from)
        }
    }

    fn has_tts_voices(&self, language_code: String) -> bool {
        self.snapshot()
            .catalog
            .has_tts_voices(&translator::LanguageCode::from(language_code))
    }

    fn installed_ocr_engines(&self, language_code: String) -> Vec<String> {
        translator::installed_ocr_engines_for_language(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn available_ocr_engines(&self, language_code: String) -> Vec<String> {
        translator::available_ocr_engines_for_language(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn plan_ocr_engine_download(
        &self,
        language_code: String,
        engine: String,
    ) -> Option<translator::DownloadPlan> {
        translator::plan_ocr_engine_download(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
            &engine,
        )
    }

    fn plan_ocr_engine_downloads(
        &self,
        language_codes: Vec<String>,
        engine: String,
    ) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_ocr_engine_downloads(&self.snapshot(), &language_codes, &engine)
    }

    fn plan_ocr_engine_upgrades(
        &self,
        language_codes: Vec<String>,
        engine: String,
    ) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_ocr_engine_upgrades(&self.snapshot(), &language_codes, &engine)
    }

    fn plan_tts_upgrades(&self, language_codes: Vec<String>) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_tts_upgrades(&self.snapshot(), &language_codes)
    }

    fn tts_upgrade_language_codes(&self) -> Vec<String> {
        translator::tts_upgrade_language_codes(&self.snapshot())
            .into_iter()
            .map(|language_code| language_code.code)
            .collect()
    }

    fn plan_repair(&self) -> translator::DownloadPlan {
        translator::plan_repair(&self.snapshot())
    }

    fn ocr_engine_ready(&self) -> bool {
        translator::ocr_engine_ready(&self.snapshot())
    }

    fn tts_sample_text(&self, language_code: String) -> Option<String> {
        self.snapshot()
            .catalog
            .tts_sample_text(&translator::LanguageCode::from(language_code))
    }

    fn tts_voice_picker_regions(
        &self,
        language_code: String,
    ) -> Vec<translator::TtsVoicePickerRegion> {
        translator::tts_voice_picker_regions(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn installed_tts_voice_picker_regions(
        &self,
        language_code: String,
    ) -> Vec<translator::TtsVoicePickerRegion> {
        translator::installed_tts_voice_picker_regions(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn warm_translation_models(&self, from_code: String, to_code: String) -> bool {
        self.session.warm(&from_code, &to_code).is_ok()
    }

    fn translate_text(
        &self,
        from_code: String,
        to_code: String,
        text: String,
        request: Arc<VoxRequest>,
    ) -> Result<String, CatalogError> {
        request.ensure_active()?;
        translator::bergamot::with_cancel(request.cancelled.clone(), || {
            self.session.translate_text(&from_code, &to_code, &text).map_err(CatalogError::from)
        })
    }

    fn translate_html_fragments(
        &self,
        from_code: String,
        to_code: String,
        fragments: Vec<String>,
    ) -> Result<Vec<String>, CatalogError> {
        self.session
            .translate_html_fragments(&from_code, &to_code, &fragments)
            .map_err(CatalogError::from)
    }

    fn translate_mixed_texts(
        &self,
        inputs: Vec<String>,
        forced_source_code: Option<String>,
        target_code: String,
        available_language_codes: Vec<String>,
    ) -> translator::MixedTextTranslationResult {
        let available = available_language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        self.session
            .translate_mixed_texts(
                &inputs,
                forced_source_code.as_deref(),
                &target_code,
                &available,
            )
            .unwrap_or_else(|_| translator::MixedTextTranslationResult::default())
    }

    /// Request cancellation of an in-flight `translate_document_path*` call.
    /// Safe to call from another thread (e.g. a UI "cancel" tap) while a
    /// document translation is running — slimt's worker pool observes it and
    /// stops within ~one batch, and the call returns `CatalogError::Cancelled`.
    /// A no-op if nothing is translating; the next document translation clears
    /// the flag at its start.
    fn cancel_ongoing_work(&self) {
        self.session.cancel_ongoing_work();
    }

    fn translate_document_path_with_progress(
        &self,
        input_path: String,
        output_path: String,
        forced_source_code: Option<String>,
        target_code: String,
        pdf_images: PdfImages,
        txt_layout: TxtLayout,
        progress: Arc<dyn DocumentProgressSink>,
    ) -> Result<String, CatalogError> {
        let options = translator::document::DocumentOptions {
            forced_source_code: forced_source_code.as_deref(),
            target_code: &target_code,
            pdf_images: pdf_images.into(),
            txt_layout: txt_layout.into(),
            fonts: &crate::android_font_provider::AndroidFontProvider,
        };
        translator::document::translate_document_path(
            &self.session,
            &input_path,
            &output_path,
            &options,
            &|event| progress.on_progress(event.into()),
            &|| progress.is_cancelled(),
        )?;
        Ok(output_path)
    }

    fn plan_download(
        &self,
        language_code: String,
        feature: Feature,
        selected_tts_pack_id: Option<String>,
    ) -> Option<translator::DownloadPlan> {
        self.session
            .plan_download(&language_code, feature, selected_tts_pack_id.as_deref())
    }

    fn download_task_installed(&self, task: translator::DownloadTask) -> bool {
        self.session.download_task_installed(&task)
    }

    fn plan_support_download_by_kind(
        &self,
        support_kind: String,
    ) -> Option<translator::DownloadPlan> {
        self.session.plan_support_download_by_kind(&support_kind)
    }

    fn prepare_delete(&self, language_code: String, feature: Feature) -> translator::DeletePlan {
        self.session.prepare_delete(&language_code, feature)
    }

    fn prepare_delete_support_by_kind(&self, support_kind: String) -> translator::DeletePlan {
        self.session.prepare_delete_support_by_kind(&support_kind)
    }

    fn prepare_delete_superseded_tts(
        &self,
        language_code: String,
        selected_pack_id: String,
    ) -> translator::DeletePlan {
        self.session
            .prepare_delete_superseded_tts(&language_code, &selected_pack_id)
    }

    fn prepare_delete_tts_pack(&self, pack_id: String) -> translator::DeletePlan {
        self.session.prepare_delete_tts_pack(&pack_id)
    }

    fn size_bytes(&self, language_code: String, feature: Feature) -> u64 {
        self.session.size_bytes(&language_code, feature)
    }

    fn support_size_bytes_by_kind(&self, support_kind: String) -> u64 {
        self.session.support_size_bytes_by_kind(&support_kind)
    }

    fn cpu_cores(&self) -> CpuCores {
        let cpu = self.session.cpu_topology();
        CpuCores {
            performance: u32::try_from(cpu.performance_cores().get()).expect("core count fits in u32"),
            total: u32::try_from(cpu.total_cores().get()).expect("core count fits in u32"),
        }
    }

    fn probe_inference_cpu(&self) -> Result<InferenceCpuProbe, CatalogError> {
        use translator::cpu_probe::DotProbe;
        let probe = self
            .session
            .probe_inference_cpu()
            .map_err(|err| CatalogError::Other {
                reason: format!("CPU probe failed: {err}"),
            })?;
        Ok(match probe {
            DotProbe::Measured(throughput) => InferenceCpuProbe::Measured {
                giga_macs_per_second: throughput.0,
            },
            DotProbe::NoDotProduct => InferenceCpuProbe::NoDotProduct,
            DotProbe::OtherArchitecture => InferenceCpuProbe::OtherArchitecture,
        })
    }

    /// `None` follows the CPU topology; `Some(n)` runs every model that splits
    /// its layers across threads on `n` of them.
    fn set_inference_threads(&self, threads: Option<u32>) -> Result<(), CatalogError> {
        let threads = match threads {
            None => translator::cpu::InferenceThreads::Auto,
            Some(count) => {
                let count = usize::try_from(count).expect("u32 fits in usize");
                let count = std::num::NonZeroUsize::new(count).ok_or_else(|| CatalogError::Other {
                    reason: "inference needs at least one thread".to_owned(),
                })?;
                translator::cpu::InferenceThreads::Fixed(count)
            }
        };
        self.session.set_inference_threads(threads);
        Ok(())
    }

    fn default_tts_pack_id(&self, language_code: String) -> Option<String> {
        self.snapshot()
            .catalog
            .default_tts_pack_id_for_language(&translator::LanguageCode::from(language_code))
    }

    fn available_tts_voices(&self, language_code: String) -> Vec<translator::TtsVoiceOption> {
        #[cfg(feature = "tts")]
        {
            return self
                .session
                .available_tts_voices(&language_code)
                .inspect_err(|err| {
                    log::error!("listing TTS voices for `{language_code}` failed: {err}")
                })
                .unwrap_or_default();
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = language_code;
            Vec::new()
        }
    }

    fn plan_speech_chunks(
        &self,
        language_code: String,
        text: String,
        pack_id: Option<String>,
        urls_and_hashtags: translator::UrlsAndHashtags,
    ) -> Result<Vec<translator::SpeechChunk>, CatalogError> {
        #[cfg(feature = "tts")]
        {
            return self
                .session
                .plan_speech_chunks(&language_code, &text, pack_id.as_deref(), urls_and_hashtags)
                .map_err(CatalogError::from);
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = (language_code, text, pack_id, urls_and_hashtags);
            Err(CatalogError::Other {
                reason: "tts feature disabled".to_string(),
            })
        }
    }

    fn synthesize_speech_pcm(
        &self,
        language_code: String,
        text: String,
        speech_speed: f32,
        voice_name: Option<String>,
        is_phonemes: bool,
        pack_id: Option<String>,
    ) -> Result<translator::PcmAudio, CatalogError> {
        #[cfg(feature = "tts")]
        {
            return self
                .session
                .synthesize_pcm(
                    &language_code,
                    &text,
                    speech_speed,
                    voice_name.as_deref(),
                    is_phonemes,
                    pack_id.as_deref(),
                )
                .map_err(CatalogError::from);
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = (
                language_code,
                text,
                speech_speed,
                voice_name,
                is_phonemes,
                pack_id,
            );
            Err(CatalogError::Other {
                reason: "tts feature disabled".to_string(),
            })
        }
    }

    fn installed_tts_voices(&self, language_code: String) -> Vec<translator::InstalledTtsPack> {
        #[cfg(feature = "tts")]
        {
            return self.session.installed_tts_voices(&language_code);
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = language_code;
            Vec::new()
        }
    }

    fn detect_document_quad(
        &self,
        rgba_bytes: Vec<u8>,
        width: u32,
        height: u32,
    ) -> Result<Option<translator::doc_align::DocumentDetection>, CatalogError> {
        #[cfg(feature = "doc-align")]
        {
            return self
                .session
                .detect_document_quad(&rgba_bytes, width, height)
                .map_err(CatalogError::from);
        }
        #[cfg(not(feature = "doc-align"))]
        {
            let _ = (rgba_bytes, width, height);
            Err(CatalogError::Other {
                reason: "doc-align feature disabled".to_string(),
            })
        }
    }

    fn warp_document_rgba(
        &self,
        rgba_bytes: Vec<u8>,
        width: u32,
        height: u32,
        quad: translator::doc_align::DocumentQuad,
        out_width: Option<u32>,
        out_height: Option<u32>,
        postprocess: bool,
    ) -> Result<translator::doc_align::WarpedImageRgba, CatalogError> {
        #[cfg(feature = "doc-align")]
        {
            return self
                .session
                .warp_document_rgba(
                    &rgba_bytes,
                    width,
                    height,
                    &quad,
                    out_width,
                    out_height,
                    postprocess,
                )
                .map_err(CatalogError::from);
        }
        #[cfg(not(feature = "doc-align"))]
        {
            let _ = (
                rgba_bytes,
                width,
                height,
                quad,
                out_width,
                out_height,
                postprocess,
            );
            Err(CatalogError::Other {
                reason: "doc-align feature disabled".to_string(),
            })
        }
    }
}

/// Screen translation shares the native pipeline with the GL thread via raw_address_for_jni.
#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Object)]
pub struct LiveScreenTracker {
    pub(crate) pipeline: Arc<translator::live_screen::LiveScreenPipeline>,
}

#[cfg(feature = "planar-tracker")]
#[uniffi::export]
impl LiveScreenTracker {
    #[uniffi::constructor]
    fn new(catalog: Arc<CatalogHandle>) -> Arc<Self> {
        let session = catalog.session_arc();
        let provider: Arc<dyn translator::font_provider::FontProvider + Send + Sync> =
            Arc::new(crate::android_font_provider::AndroidFontProvider);
        Arc::new(Self {
            pipeline: translator::live_screen::LiveScreenPipeline::new(session, provider),
        })
    }

    fn raw_address_for_jni(&self) -> u64 {
        Arc::as_ptr(&self.pipeline) as u64
    }

    fn set_languages(&self, from_code: String, to_code: String, is_auto_source: bool) {
        self.pipeline
            .set_languages(&from_code, &to_code, is_auto_source);
    }

    fn clear_overlay(&self) {
        self.pipeline.clear_overlay();
    }

    /// Restrict OCR + the motion monitor to a normalized `[0,1]` region, or pass
    /// `None` to translate the whole screen.
    fn set_region(&self, region: Option<ScreenRegion>) {
        self.pipeline.set_region(region.map(Into::into));
    }
}

/// A capture region in normalized `[0,1]` coordinates (origin top-left).
#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Record, Clone, Copy, Debug)]
pub struct ScreenRegion {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

#[cfg(feature = "planar-tracker")]
impl From<ScreenRegion> for translator::live_screen::NormRect {
    fn from(r: ScreenRegion) -> Self {
        translator::live_screen::NormRect {
            left: r.left,
            top: r.top,
            right: r.right,
            bottom: r.bottom,
        }
    }
}

#[cfg(feature = "ppocr")]
impl CatalogHandle {
    pub(crate) fn session_arc(&self) -> Arc<translator::TranslatorSession> {
        Arc::clone(&self.session)
    }
}

/// Per-call cancellation; a new keystroke must never abort a document or HTTP request.
#[derive(uniffi::Object, Default)]
pub struct VoxRequest {
    cancelled: Arc<std::sync::atomic::AtomicBool>,
}

impl VoxRequest {
    fn ensure_active(&self) -> Result<(), CatalogError> {
        if self.cancelled.load(std::sync::atomic::Ordering::Relaxed) {
            return Err(CatalogError::Cancelled);
        }
        Ok(())
    }
}

#[uniffi::export]
impl VoxRequest {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> { Arc::new(Self::default()) }

    pub fn cancel(&self) {
        self.cancelled.store(true, std::sync::atomic::Ordering::Relaxed);
    }
}
