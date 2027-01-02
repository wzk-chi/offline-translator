use translator::language_detect::detect_language_robust_code;

/// A detection candidate and the writing system the catalog records for it.
/// The script travels with the code because this entry point is free-standing
/// and has no catalog to resolve one against.
#[derive(uniffi::Record)]
pub struct AvailableLanguage {
    pub code: String,
    pub script: translator::script::Script,
}

#[uniffi::export]
pub fn detect_language_robust_code_record(
    text: String,
    hint: Option<String>,
    available_languages: Vec<AvailableLanguage>,
    is_html: bool,
) -> Option<String> {
    let text = if is_html {
        translator::html_translate::translatable_text(std::slice::from_ref(&text))
    } else {
        text
    };
    let hint = hint.map(translator::LanguageCode::from);
    let available = available_languages
        .into_iter()
        .map(|language| translator::api::ScriptedLanguage {
            code: translator::LanguageCode::from(language.code),
            script: language.script,
        })
        .collect::<Vec<_>>();
    detect_language_robust_code(&text, hint.as_ref(), &available).map(|code| code.code)
}
