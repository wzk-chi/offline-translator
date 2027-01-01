//! Shared offline VoxNexus inference for every TranslatorSession.
use std::ffi::{CString, c_char, c_void};
use std::path::Path;
use std::sync::{Mutex, atomic::{AtomicBool, Ordering}};
use crate::translate::{TranslationPlan, TranslationWithAlignment};

unsafe extern "C" {
    fn vox_load(path: *const c_char, threads: i32) -> bool;
    fn vox_release();
    fn vox_generate(text: *const c_char, source: *const c_char, target: *const c_char, out: *mut u8,
                    capacity: i32, max_chars: i32, cancelled: extern "C" fn(*mut c_void) -> bool, flag: *mut c_void) -> i32;
}

static INFERENCE: Mutex<()> = Mutex::new(());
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

fn load(dir: &Path) -> Result<(), String> {
    let threads = if LOW_MEMORY.load(Ordering::Relaxed) { 2 } else { 3 };
    let path = CString::new(dir.join("vox.gguf").as_os_str().as_encoded_bytes())
        .map_err(|e| e.to_string())?;
    unsafe { vox_load(path.as_ptr(), threads) }
        .then_some(()).ok_or_else(|| "Unable to load VoxNexus".to_owned())
}

pub fn release(low_memory: bool) {
    LOW_MEMORY.store(low_memory, Ordering::Relaxed);
    if let Ok(_guard) = INFERENCE.try_lock() {
        unsafe { vox_release(); }
    }
}

// Serialize activation with translation. Publish only after a successful trial.
pub fn activate(base: &str, enable: bool) -> bool {
    let _guard = INFERENCE.lock().unwrap();
    let dir = Path::new(base).join("hy-mt3");
    let active = dir.join("active");
    unsafe { vox_release(); }
    if !enable {
        return !active.exists() || std::fs::remove_file(active).is_ok();
    }
    let tmp = dir.join("active.tmp");
    let ok = load(&dir).is_ok()
        && segment("你好", ("zho_Hans", "eng_Latn"), &NEVER, false, 0)
            .is_ok_and(|s| s.chars().any(|c| c.is_ascii_alphabetic()))
        && std::fs::write(&tmp, "vox").and_then(|_| std::fs::rename(tmp, active)).is_ok();
    if !ok { unsafe { vox_release(); } }
    ok
}

fn segment(text: &str, route: (&str, &str), cancel: &AtomicBool, image: bool, depth: usize) -> Result<String, String> {
    if cancel.load(Ordering::Relaxed) { return Err("Cancelled".into()); }
    if text.trim().is_empty() || !text.chars().any(char::is_alphabetic)
        || (!text.contains(char::is_whitespace) && (text.starts_with("https://") || text.starts_with("http://"))) {
        return Ok(text.to_string());
    }
    let input = text.trim().replace('\0', " ");
    let mut bytes = vec![0u8; 65536];
    let flag = std::ptr::from_ref(cancel).cast_mut().cast();
    let source = CString::new(route.0).unwrap();
    let target = CString::new(route.1).unwrap();
    // Bound runaway generation on short OCR snippets, allowing for translation expansion.
    let max_chars = if image {
        match input.chars().count() {
            n @ 1..=48 => (n as i32 * 8).max(64),
            _ => 0,
        }
    } else { 0 };
    let value = CString::new(input).unwrap();
    let n = unsafe { vox_generate(value.as_ptr(), source.as_ptr(), target.as_ptr(),
                                  bytes.as_mut_ptr(), bytes.len() as i32, max_chars, cancelled, flag) };
    if cancel.load(Ordering::Relaxed) { return Err("Cancelled".into()); }
    if n == -3 || (n == -2 && max_chars > 0) {
        return Err("Excessive output for short image text".into());
    }
    if n == -2 && depth < 20 {
        let middle = text.len() / 2;
        let boundaries = || text.char_indices().skip(1);
        let split = boundaries()
            .filter(|(idx, _)| *idx >= middle / 2 && *idx <= middle + middle / 2)
            .filter(|(idx, c)| c.is_whitespace() || text[..*idx].ends_with(['。','！','？','；','.','!','?']))
            .min_by_key(|(idx, _)| idx.abs_diff(middle))
            .or_else(|| boundaries().min_by_key(|(idx, _)| idx.abs_diff(middle)))
            .ok_or("Translation exceeds context")?.0;
        let (left, right) = text.split_at(split);
        let mut result = segment(left, route, cancel, image, depth + 1)?;
        result.push_str(&segment(right, route, cancel, image, depth + 1)?);
        return Ok(result);
    }
    if n < 0 { return Err("Translation failed or exceeded context".into()); }
    bytes.truncate(n as usize);
    let output = String::from_utf8(bytes).map_err(|e| e.to_string())?;
    if output.trim().is_empty() { return Err("Empty translation".into()); }
    let leading = &text[..text.len() - text.trim_start().len()];
    let trailing = &text[text.trim_end().len()..];
    Ok(format!("{leading}{}{trailing}", output.trim()))
}

// Upstream session/overlay types refer to this name. There is no legacy backend.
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
        let _guard = INFERENCE.lock().unwrap();
        if flag.load(Ordering::Relaxed) { return Ok(None); }
        let waited = started.elapsed();
        let dir = Path::new(&plan.base).join("hy-mt3");
        if !std::fs::read_to_string(dir.join("active")).is_ok_and(|s| s == "vox") {
            return Err("VoxNexus is not installed".into());
        }
        load(&dir)?;
        let mut repeated = std::collections::HashMap::<&str, String>::new();
        let total: usize = inputs.iter().map(String::len).sum();
        let mut done = 0;
        let mut results = Vec::with_capacity(inputs.len());
        for input in inputs {
            let mut translated = String::new();
            for (i, line) in input.split('\n').enumerate() {
                if i > 0 { translated.push('\n'); }
                if flag.load(Ordering::Relaxed) { return Ok(None); }
                if let Some(value) = repeated.get(line) {
                    translated.push_str(value);
                    continue;
                }
                let value = segment(line, plan.vox, flag, image, 0);
                if flag.load(Ordering::Relaxed) { return Ok(None); }
                let value = value?;
                translated.push_str(&value);
                if image && inputs.len() > 1 { repeated.insert(line, value); }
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
mod image_tests {
    use super::*;
    use std::sync::Arc;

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
