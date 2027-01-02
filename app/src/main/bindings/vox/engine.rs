//! Shared offline VoxNexus inference for every TranslatorSession.
use std::ffi::{CString, c_char, c_void};
use std::path::Path;
use std::sync::{Mutex, atomic::{AtomicBool, Ordering}};
use translator_core::catalog::LanguageCatalog;
use crate::translate::{TranslationPlan, TranslationWithAlignment};

unsafe extern "C" {
    fn vox_load(path: *const c_char, threads: i32) -> bool;
    fn vox_release();
    fn vox_generate(text: *const c_char, source: *const c_char, target: *const c_char, out: *mut u8,
                    capacity: i32, max_chars: i32, cancelled: extern "C" fn(*mut c_void) -> bool, flag: *mut c_void) -> i32;
}

// The guard owns the identity of the single loaded native context.
static INFERENCE: Mutex<Option<String>> = Mutex::new(None);
#[derive(Clone)]
struct Request {
    cancel: std::sync::Arc<AtomicBool>,
    image: bool,
}

thread_local! {
    static REQUEST: std::cell::RefCell<Option<Request>> = const { std::cell::RefCell::new(None) };
}

fn with_request<T>(request: Request, work: impl FnOnce() -> T) -> T {
    struct Reset(Option<Request>);
    impl Drop for Reset {
        fn drop(&mut self) { REQUEST.set(self.0.take()); }
    }
    let _reset = Reset(REQUEST.replace(Some(request)));
    work()
}

pub fn with_cancel<T>(cancel: std::sync::Arc<AtomicBool>, work: impl FnOnce() -> T) -> T {
    with_request(Request { cancel, image: false }, work)
}

pub fn with_image_request<T>(cancel: std::sync::Arc<AtomicBool>, work: impl FnOnce() -> T) -> T {
    with_request(Request { cancel, image: true }, work)
}

static NEVER: AtomicBool = AtomicBool::new(false);
static LOW_MEMORY: AtomicBool = AtomicBool::new(false);

pub struct TranslateCtx<'a> {
    pub cancel: &'a AtomicBool,
    pub on_progress: &'a (dyn Fn(usize, usize) + Sync),
}

extern "C" fn cancelled(data: *mut c_void) -> bool {
    // Synchronous call only. C++ never retains the borrowed flag.
    unsafe { (*data.cast::<AtomicBool>()).load(Ordering::Relaxed) }
}

fn load(path: &Path) -> Result<(), String> {
    let threads = if LOW_MEMORY.load(Ordering::Relaxed) { 2 } else { 3 };
    let path = CString::new(path.as_os_str().as_encoded_bytes())
        .map_err(|e| e.to_string())?;
    unsafe { vox_load(path.as_ptr(), threads) }
        .then_some(()).ok_or_else(|| "Unable to load VoxNexus".to_owned())
}

pub fn release(low_memory: bool) {
    LOW_MEMORY.store(low_memory, Ordering::Relaxed);
    if let Ok(mut loaded) = INFERENCE.try_lock() {
        unsafe { vox_release(); }
        *loaded = None;
    }
}

// Publish the verified file only after a successful trial. Renaming the file
// keeps its mapping valid, so the first real translation reuses the context.
pub fn install(base: &str) -> bool {
    let mut loaded = INFERENCE.lock().unwrap();
    *loaded = None;
    let model = Path::new(base).join(LanguageCatalog::VOX_MODEL);
    let part = model.with_file_name("model.part.gguf");
    let mut trial = String::new();
    let ok = load(&part).is_ok()
        && Batch::new(("zho_Hans", "eng_Latn"), &NEVER, false).append("你好", &mut trial, 0).is_ok()
        && trial.chars().any(|c| c.is_ascii_alphabetic())
        && std::fs::rename(part, model).is_ok();
    if ok {
        *loaded = Some(base.to_owned());
    } else {
        unsafe { vox_release(); }
    }
    ok
}

pub fn uninstall(base: &str) -> bool {
    let mut loaded = INFERENCE.lock().unwrap();
    if loaded.as_deref() == Some(base) {
        unsafe { vox_release(); }
        *loaded = None;
    }
    let model = Path::new(base).join(LanguageCatalog::VOX_MODEL);
    match std::fs::remove_file(model) {
        Ok(()) => true,
        Err(e) => e.kind() == std::io::ErrorKind::NotFound,
    }
}

// A batch uses one direction and one output buffer, including split retries.
struct Batch<'a> {
    source: CString,
    target: CString,
    cancel: &'a AtomicBool,
    image: bool,
    buffer: Vec<u8>,
}

impl<'a> Batch<'a> {
    fn new(route: (&str, &str), cancel: &'a AtomicBool, image: bool) -> Self {
        Self {
            source: CString::new(route.0).unwrap(),
            target: CString::new(route.1).unwrap(),
            cancel,
            image,
            buffer: Vec::new(),
        }
    }

    fn append(&mut self, text: &str, out: &mut String, depth: usize) -> Result<(), String> {
        if self.cancel.load(Ordering::Relaxed) { return Err("Cancelled".into()); }
        let start = text.trim_start();
        let input = start.trim_end();
        if !input.chars().any(char::is_alphabetic)
            || ((text.starts_with("https://") || text.starts_with("http://")) && !text.contains(char::is_whitespace)) {
            out.push_str(text);
            return Ok(());
        }

        // Bound runaway generation on short OCR snippets.
        let max_chars = if self.image {
            match input.chars().take(49).count() {
                n @ 1..=48 => (n as i32 * 8).max(64),
                _ => 0,
            }
        } else { 0 };
        let value = CString::new(input.replace('\0', " ")).unwrap();
        let flag = std::ptr::from_ref(self.cancel).cast_mut().cast();
        self.buffer.resize(65536, 0);
        let n = unsafe {
            vox_generate(value.as_ptr(), self.source.as_ptr(), self.target.as_ptr(),
                         self.buffer.as_mut_ptr(), self.buffer.len() as i32, max_chars, cancelled, flag)
        };
        if self.cancel.load(Ordering::Relaxed) { return Err("Cancelled".into()); }
        if n == -3 || (n == -2 && max_chars > 0) {
            return Err("Excessive output for short image text".into());
        }
        if n == -2 && depth < 20 {
            let (left, right) = split_segment(text).ok_or("Translation exceeds context")?;
            self.append(left, out, depth + 1)?;
            return self.append(right, out, depth + 1);
        }
        if n < 0 { return Err("Translation failed or exceeded context".into()); }
        let output = std::str::from_utf8(&self.buffer[..n as usize]).map_err(|e| e.to_string())?.trim();
        if output.is_empty() { return Err("Empty translation".into()); }
        out.push_str(&text[..text.len() - start.len()]);
        out.push_str(output);
        out.push_str(&start[input.len()..]);
        Ok(())
    }
}

fn split_segment(text: &str) -> Option<(&str, &str)> {
    let middle = text.len() / 2;
    let boundaries = || text.char_indices().skip(1);
    let (split, _) = boundaries()
        .filter(|(idx, _)| *idx >= middle / 2 && *idx <= middle + middle / 2)
        .filter(|(idx, c)| c.is_whitespace() || text[..*idx].ends_with(['。','！','？','；','.','!','?']))
        .min_by_key(|(idx, _)| idx.abs_diff(middle))
        .or_else(|| boundaries().min_by_key(|(idx, _)| idx.abs_diff(middle)))?;
    Some(text.split_at(split))
}

// Upstream sessions and overlays use this type name.
pub struct BergamotEngine;
impl BergamotEngine {
    pub fn new() -> Self { Self }
    pub fn evict_involving(&mut self, _: &str) {}

    pub fn run(&self, plan: &TranslationPlan, inputs: &[String],
               ctx: Option<&TranslateCtx>) -> Result<Option<Vec<String>>, String> {
        // OCR supplies a local, never-set TranslateCtx flag. Respect the caller's
        // request during aligned translation as well as plain translation.
        let request = REQUEST.with(|slot| slot.borrow().clone());
        let image = request.as_ref().is_some_and(|r| r.image);
        let flag = request.as_ref().map(|r| r.cancel.as_ref())
            .or_else(|| ctx.map(|c| c.cancel)).unwrap_or(&NEVER);
        if flag.load(Ordering::Relaxed) { return Ok(None); }
        let started = std::time::Instant::now();
        let mut loaded = INFERENCE.lock().unwrap();
        if flag.load(Ordering::Relaxed) { return Ok(None); }
        let waited = started.elapsed();
        if loaded.as_deref() != Some(plan.base.as_str()) {
            *loaded = None;
            load(&Path::new(&plan.base).join(LanguageCatalog::VOX_MODEL))?;
            *loaded = Some(plan.base.clone());
        }
        if inputs.is_empty() { return Ok(Some(Vec::new())); }
        let mut batch = Batch::new(plan.vox, flag, image);
        // Bound the batch-local cache for repeated OCR blocks and HTML fragments.
        let mut repeated = std::collections::HashMap::<&str, String>::new();
        let mut cache_bytes_left = 512 * 1024usize;
        let total: usize = inputs.iter().map(String::len).sum();
        let mut done = 0;
        let mut results = Vec::with_capacity(inputs.len());
        for input in inputs {
            let mut translated = String::with_capacity(input.len());
            for (i, line) in input.split('\n').enumerate() {
                if i > 0 { translated.push('\n'); }
                if flag.load(Ordering::Relaxed) { return Ok(None); }
                let cache = inputs.len() > 1 && !line.is_empty() && line.len() <= 512;
                if cache {
                    if let Some(value) = repeated.get(line) {
                        translated.push_str(value);
                        continue;
                    }
                }
                let start = translated.len();
                let result = batch.append(line, &mut translated, 0);
                if flag.load(Ordering::Relaxed) { return Ok(None); }
                result?;
                let value = &translated[start..];
                if cache && repeated.len() < 1024 && value.len() <= cache_bytes_left {
                    cache_bytes_left -= value.len();
                    repeated.insert(line, value.to_owned());
                }
            }
            results.push(translated);
            done += input.len();
            if let Some(ctx) = ctx { (ctx.on_progress)(done, total); }
        }
        if image {
            log::info!("Image translation: blocks={} bytes={} wait_ms={} total_ms={}",
                inputs.len(), total, waited.as_millis(), started.elapsed().as_millis());
        }
        Ok(Some(results))
    }

    pub fn aligned(&self, plan: &TranslationPlan, inputs: &[String], ctx: Option<&TranslateCtx>)
        -> Result<Option<Vec<TranslationWithAlignment>>, String> {
        Ok(self.run(plan, inputs, ctx)?.map(|texts| inputs.iter().zip(texts)
            .map(|(source, translated_text)| TranslationWithAlignment {
                source_text: source.clone(), translated_text, alignments: Vec::new(),
            }).collect()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    #[test]
    fn split_preserves_unicode_and_never_retries_an_unchanged_segment() {
        for text in ["你好。世界", "hello world", "😀中", "ab"] {
            let (left, right) = split_segment(text).unwrap();
            assert!(!left.is_empty() && !right.is_empty());
            assert_eq!(format!("{left}{right}"), text);
        }
        assert_eq!(split_segment("中"), None);
    }

    #[test]
    fn passthrough_lines_preserve_whitespace_without_allocating_inference_buffer() {
        let mut batch = Batch::new(("eng_Latn", "zho_Hans"), &NEVER, false);
        let mut out = String::new();
        for text in [" \t", "123。", "https://example.org", "\r"] {
            batch.append(text, &mut out, 0).unwrap();
        }
        assert_eq!(out, " \t123。https://example.org\r");
        assert!(batch.buffer.is_empty());
    }

    #[test]
    fn cancelled_image_bypasses_model_even_with_local_ocr_context() {
        let plan = TranslationPlan { base: String::new(), vox: ("eng_Latn", "zho_Hans") };
        let ocr = TranslateCtx { cancel: &NEVER, on_progress: &|_, _| {} };
        let cancelled = Arc::new(AtomicBool::new(true));
        with_image_request(cancelled, || {
            let engine = BergamotEngine::new();
            let lines = vec!["Hello".to_owned()];
            assert!(matches!(engine.aligned(&plan, &lines, Some(&ocr)), Ok(None)));
            assert!(matches!(engine.run(&plan, &lines, None), Ok(None)));
        });
        assert!(REQUEST.with(|slot| slot.borrow().is_none()));
    }
}
