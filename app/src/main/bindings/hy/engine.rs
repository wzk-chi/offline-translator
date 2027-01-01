//! Shared offline Hy-MT3 and VoxNexus inference for every TranslatorSession.
use std::ffi::{CString, c_char, c_void};
use std::path::Path;
use std::sync::{Mutex, atomic::{AtomicBool, Ordering}};
use crate::translate::{TranslationPlan, TranslationWithAlignment};

unsafe extern "C" {
    fn vox_load(path: *const c_char, threads: i32) -> bool;
    fn vox_release();
    fn vox_generate(text: *const c_char, source: *const c_char, target: *const c_char, out: *mut u8,
                    capacity: i32, cancelled: extern "C" fn(*mut c_void) -> bool, flag: *mut c_void) -> i32;
    fn hy_load(path: *const c_char, context: i32, threads: i32) -> bool;
    fn hy_release();
    fn hy_generate(prompt: *const c_char, prefix: *const c_char, out: *mut u8, capacity: i32,
                   cancelled: extern "C" fn(*mut c_void) -> bool, flag: *mut c_void) -> i32;
}

static INFERENCE: Mutex<()> = Mutex::new(());
thread_local! {
    static CANCEL: std::cell::RefCell<std::sync::Arc<AtomicBool>> = std::cell::RefCell::default();
}

pub fn with_cancel<T>(flag: std::sync::Arc<AtomicBool>, work: impl FnOnce() -> T) -> T {
    struct Reset(std::sync::Arc<AtomicBool>);
    impl Drop for Reset {
        fn drop(&mut self) { CANCEL.set(self.0.clone()); }
    }
    let _reset = Reset(CANCEL.replace(flag));
    work()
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

fn load(dir: &Path, tier: &str) -> Result<(), String> {
    let reduced = LOW_MEMORY.load(Ordering::Relaxed);
    let path = CString::new(dir.join(format!("{tier}.gguf")).as_os_str().as_encoded_bytes())
        .map_err(|e| e.to_string())?;
    let (size, threads) = match tier {
        "vox" => {
            unsafe { hy_release() };
            return unsafe { vox_load(path.as_ptr(), if reduced { 2 } else { 3 }) }
                .then_some(()).ok_or_else(|| "Unable to load VoxNexus".to_owned());
        }
        "compact" => (1536, 3),
        "light" => (1024, 2),
        "balanced" => (2048, 3),
        "quality" => (4096, 4),
        _ => return Err("Unknown translation profile".into()),
    };
    let loaded = unsafe {
        vox_release();
        (!reduced && size > 1024 && hy_load(path.as_ptr(), size, threads))
            || hy_load(path.as_ptr(), 1024, 2)
    };
    if loaded {
        Ok(())
    } else {
        Err("Unable to load translation model".into())
    }
}

pub fn release(low_memory: bool) {
    LOW_MEMORY.store(low_memory, Ordering::Relaxed);
    if let Ok(_guard) = INFERENCE.try_lock() {
        unsafe { hy_release(); vox_release(); }
    }
}

// An activation and a batch cannot interleave. Only commit the pointer after
// decoding a complete response. A failed switch reloads the old file on demand.
pub fn activate(base: &str, tier: &str) -> bool {
    let _guard = INFERENCE.lock().unwrap();
    let dir = Path::new(base).join("hy-mt3");
    let active = dir.join("active");
    unsafe { hy_release(); vox_release(); }
    if tier.is_empty() {
        return !active.exists() || std::fs::remove_file(active).is_ok();
    }
    let tmp = dir.join("active.tmp");
    let route = if tier == "vox" { Route::Vox("zho_Hans", "eng_Latn") } else { Route::Hy("英语") };
    let ok = load(&dir, tier).is_ok()
        && segment("你好", route, "", &NEVER, 0).is_ok_and(|s| s.chars().any(|c| c.is_ascii_alphabetic()))
        && std::fs::write(&tmp, tier).and_then(|_| std::fs::rename(tmp, active)).is_ok();
    if !ok { unsafe { hy_release(); vox_release(); } }
    ok
}

#[derive(Clone, Copy)]
enum Route<'a> {
    Hy(&'a str),
    Vox(&'static str, &'static str),
}

fn segment(text: &str, route: Route<'_>, prefix: &str, cancel: &AtomicBool, depth: usize) -> Result<String, String> {
    if cancel.load(Ordering::Relaxed) { return Err("Cancelled".into()); }
    if text.trim().is_empty() || !text.chars().any(char::is_alphabetic)
        || (!text.contains(char::is_whitespace) && (text.starts_with("https://") || text.starts_with("http://"))) {
        return Ok(text.to_string());
    }
    let input = text.trim().replace('\0', " ");
    let mut bytes = vec![0u8; 65536];
    let flag = std::ptr::from_ref(cancel).cast_mut().cast();
    let n = match route {
        Route::Hy(target) => {
            let prompt = CString::new(format!("将以下文本翻译为{target}，注意只需要输出翻译后的结果，不要额外解释：\n\n{input}"))
                .map_err(|e| e.to_string())?;
            let start = CString::new(prefix).map_err(|e| e.to_string())?;
            unsafe { hy_generate(prompt.as_ptr(), start.as_ptr(), bytes.as_mut_ptr(), bytes.len() as i32, cancelled, flag) }
        }
        Route::Vox(from, to) => {
            let source = CString::new(from).unwrap();
            let target = CString::new(to).unwrap();
            let value = CString::new(input).unwrap();
            unsafe { vox_generate(value.as_ptr(), source.as_ptr(), target.as_ptr(),
                                  bytes.as_mut_ptr(), bytes.len() as i32, cancelled, flag) }
        }
    };
    if n == -2 && depth < 20 && prefix.is_empty() {
        let middle = text.len() / 2;
        let boundaries = || text.char_indices().skip(1);
        let split = boundaries()
            .filter(|(idx, _)| *idx >= middle / 2 && *idx <= middle + middle / 2)
            .filter(|(idx, c)| c.is_whitespace() || text[..*idx].ends_with(['。','！','？','；','.','!','?']))
            .min_by_key(|(idx, _)| idx.abs_diff(middle))
            .or_else(|| boundaries().min_by_key(|(idx, _)| idx.abs_diff(middle)))
            .ok_or("Translation exceeds context")?.0;
        let (left, right) = text.split_at(split);
        let mut result = segment(left, route, "", cancel, depth + 1)?;
        result.push_str(&segment(right, route, "", cancel, depth + 1)?);
        return Ok(result);
    }
    if n < 0 { return Err("Translation failed or exceeded context".into()); }
    bytes.truncate(n as usize);
    let output = String::from_utf8(bytes).map_err(|e| e.to_string())?;
    if output.trim().is_empty() && prefix.is_empty() { return Err("Empty translation".into()); }
    let leading = &text[..text.len() - text.trim_start().len()];
    let trailing = &text[text.trim_end().len()..];
    Ok(format!("{leading}{prefix}{}{trailing}", if prefix.is_empty() { output.trim() } else { output.trim_end() }))
}

// Upstream session/overlay types refer to this name. There is no legacy backend.
pub struct BergamotEngine;
impl BergamotEngine {
    pub fn new() -> Self { Self }
    pub fn evict_involving(&mut self, _: &str) {}

    pub fn run(&self, plan: &TranslationPlan, inputs: &[String], prefix: &str,
               ctx: Option<&TranslateCtx>) -> Result<Option<Vec<String>>, String> {
        let _guard = INFERENCE.lock().unwrap();
        let dir = Path::new(&plan.base).join("hy-mt3");
        let tier = std::fs::read_to_string(dir.join("active")).map_err(|e| e.to_string())?;
        let local = CANCEL.with(|cell| cell.borrow().clone());
        let flag = ctx.map_or(local.as_ref(), |c| c.cancel);
        if flag.load(Ordering::Relaxed) { return Ok(None); }
        let route = if tier == "vox" {
            if !prefix.is_empty() { return Err("Forced prefix unavailable on VoxNexus".into()); }
            let (from, to) = plan.vox.ok_or("Unsupported VoxNexus language pair")?;
            Route::Vox(from, to)
        } else {
            Route::Hy(&plan.target)
        };
        load(&dir, &tier)?;
        let total: usize = inputs.iter().map(String::len).sum();
        let mut done = 0;
        let mut results = Vec::with_capacity(inputs.len());
        for input in inputs {
            let mut translated = String::new();
            for (i, line) in input.split('\n').enumerate() {
                if i > 0 { translated.push('\n'); }
                let value = segment(line, route, if i == 0 { prefix } else { "" }, flag, 0);
                if flag.load(Ordering::Relaxed) { return Ok(None); }
                translated.push_str(&value?);
            }
            results.push(translated);
            done += input.len();
            if let Some(ctx) = ctx { (ctx.on_progress)(done, total); }
        }
        Ok(Some(results))
    }

    pub fn aligned(&self, plan: &TranslationPlan, inputs: &[String], ctx: Option<&TranslateCtx>)
        -> Result<Option<Vec<TranslationWithAlignment>>, String> {
        Ok(self.run(plan, inputs, "", ctx)?.map(|texts| inputs.iter().zip(texts)
            .map(|(source, translated_text)| TranslationWithAlignment {
                source_text: source.clone(), translated_text, alignments: Vec::new(),
            }).collect()))
    }
}
