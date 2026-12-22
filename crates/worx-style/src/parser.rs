//! Internal `lightningcss` parser adapter.
//!
//! Converts CSS source text into owned, `lightningcss`-free rule and token structures
//! while preserving UTF-16 start `line` (0-indexed) and `column` (1-indexed) diagnostics.

use crate::{CssDiagnostic, DiagnosticSeverity, ThemeMode};
use lightningcss::media_query::{
    MediaCondition, MediaFeatureId, MediaFeatureName, MediaFeatureValue, MediaList, Operator,
    Qualifier, QueryFeature,
};
use lightningcss::properties::custom::CustomPropertyName;
use lightningcss::properties::Property;
use lightningcss::rules::{CssRule, CssRuleList};
use lightningcss::stylesheet::{ParserFlags, ParserOptions, PrinterOptions, StyleSheet};
use lightningcss::traits::ToCss;
use std::collections::BTreeMap;
use std::sync::{Arc, RwLock};

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct RawDeclaration {
    pub(crate) name: String,
    pub(crate) value: String,
    pub(crate) important: bool,
    pub(crate) line: u32,
    pub(crate) column: u32,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum SelectorTarget {
    /// Matches `:root` (or theme-scoped `:root[data-theme="..."]` / `.theme-dark`).
    Root,
    /// Matches nodes whose normalized `css_class` list contains ALL listed class names.
    Classes(Vec<String>),
    /// Valid CSS selector that does not match LinoWorx scene nodes (preserved silently).
    Other,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct ParsedRule {
    pub(crate) target: SelectorTarget,
    pub(crate) theme_scope: Option<ThemeMode>,
    pub(crate) specificity: u32,
    pub(crate) order: usize,
    pub(crate) declarations: Vec<RawDeclaration>,
}

#[derive(Clone, Debug, Default)]
pub(crate) struct ParsedSheet {
    pub(crate) base_tokens: BTreeMap<String, String>,
    pub(crate) light_tokens: BTreeMap<String, String>,
    pub(crate) dark_tokens: BTreeMap<String, String>,
    pub(crate) rules: Vec<ParsedRule>,
    pub(crate) diagnostics: Vec<CssDiagnostic>,
}

pub(crate) fn parse_stylesheet(css: &str) -> ParsedSheet {
    let mut sheet_out = ParsedSheet::default();

    // Pre-check balanced braces, parentheses, and brackets outside strings/comments so
    // unclosed blocks (which CSS Syntax Level 3 auto-closes at EOF) are caught cleanly.
    check_delimiter_balance(css, &mut sheet_out.diagnostics);

    let warnings = Arc::new(RwLock::new(Vec::new()));
    let options = ParserOptions {
        error_recovery: true,
        warnings: Some(Arc::clone(&warnings)),
        flags: ParserFlags::NESTING,
        ..Default::default()
    };

    let parsed = match StyleSheet::parse(css, options) {
        Ok(ss) => Some(ss),
        Err(err) => {
            let (line, column) = err
                .loc
                .as_ref()
                .map_or((0, 1), |loc| (loc.line, loc.column));
            sheet_out.diagnostics.push(CssDiagnostic {
                line,
                column,
                message: err.kind.to_string(),
                severity: DiagnosticSeverity::Error,
            });
            None
        }
    };

    if let Ok(collected) = warnings.read() {
        for err in collected.iter() {
            let (line, column) = err
                .loc
                .as_ref()
                .map_or((0, 1), |loc| (loc.line, loc.column));
            sheet_out.diagnostics.push(CssDiagnostic {
                line,
                column,
                message: err.kind.to_string(),
                severity: DiagnosticSeverity::Error,
            });
        }
    }

    if let Some(ss) = parsed {
        let mut next_order = 0usize;
        walk_rule_list(&ss.rules, None, &mut next_order, &mut sheet_out);
    }

    sheet_out
}

fn walk_rule_list(
    rules: &CssRuleList<'_>,
    media_theme: Option<ThemeMode>,
    next_order: &mut usize,
    out: &mut ParsedSheet,
) {
    for rule in &rules.0 {
        match rule {
            CssRule::Style(style_rule) => {
                let line = style_rule.loc.line;
                let column = style_rule.loc.column;
                let decls = extract_declarations(&style_rule.declarations, line, column, out);
                for sel in &style_rule.selectors.0 {
                    let sel_str = sel
                        .to_css_string(PrinterOptions::default())
                        .unwrap_or_default();
                    let (target, sel_theme, specificity) = classify_selector(&sel_str);
                    let effective_theme = match (media_theme, sel_theme) {
                        (Some(m), Some(s)) if m != s => continue,
                        (Some(m), _) => Some(m),
                        (None, Some(s)) => Some(s),
                        (None, None) => None,
                    };

                    if matches!(target, SelectorTarget::Root) {
                        for d in &decls {
                            if d.name.starts_with("--") {
                                match effective_theme {
                                    None => {
                                        out.base_tokens.insert(d.name.clone(), d.value.clone());
                                    }
                                    Some(ThemeMode::Light) => {
                                        out.light_tokens.insert(d.name.clone(), d.value.clone());
                                    }
                                    Some(ThemeMode::Dark) => {
                                        out.dark_tokens.insert(d.name.clone(), d.value.clone());
                                    }
                                }
                            }
                        }
                    }

                    let non_custom_decls: Vec<RawDeclaration> = decls
                        .iter()
                        .filter(|d| !d.name.starts_with("--"))
                        .cloned()
                        .collect();
                    if !non_custom_decls.is_empty() && matches!(target, SelectorTarget::Classes(_))
                    {
                        out.rules.push(ParsedRule {
                            target,
                            theme_scope: effective_theme,
                            specificity,
                            order: *next_order,
                            declarations: non_custom_decls,
                        });
                        *next_order = next_order.saturating_add(1);
                    }
                }

                if !style_rule.rules.0.is_empty() {
                    walk_rule_list(&style_rule.rules, media_theme, next_order, out);
                }
            }
            CssRule::Media(media_rule) => {
                let query_theme = detect_media_theme(&media_rule.query);
                let effective = match (media_theme, query_theme) {
                    (Some(m), Some(q)) if m != q => continue,
                    (Some(m), _) => Some(m),
                    (None, Some(q)) => Some(q),
                    (None, None) => None,
                };
                walk_rule_list(&media_rule.rules, effective, next_order, out);
            }
            CssRule::LayerBlock(layer) => {
                walk_rule_list(&layer.rules, media_theme, next_order, out);
            }
            CssRule::Supports(supports) => {
                walk_rule_list(&supports.rules, media_theme, next_order, out);
            }
            CssRule::Container(container) => {
                walk_rule_list(&container.rules, media_theme, next_order, out);
            }
            CssRule::Scope(scope) => {
                walk_rule_list(&scope.rules, media_theme, next_order, out);
            }
            CssRule::StartingStyle(starting) => {
                walk_rule_list(&starting.rules, media_theme, next_order, out);
            }
            _ => {}
        }
    }
}

fn extract_declarations(
    block: &lightningcss::declaration::DeclarationBlock<'_>,
    rule_line: u32,
    rule_column: u32,
    out: &mut ParsedSheet,
) -> Vec<RawDeclaration> {
    let mut decls =
        Vec::with_capacity(block.declarations.len() + block.important_declarations.len());

    for (slice, important) in [
        (&block.declarations, false),
        (&block.important_declarations, true),
    ] {
        for prop in slice {
            let (name, value) = match prop {
                Property::Custom(custom) => {
                    let raw_name = match &custom.name {
                        CustomPropertyName::Custom(d) => d.as_ref().to_string(),
                        CustomPropertyName::Unknown(u) => u.as_ref().to_ascii_lowercase(),
                    };
                    let val = prop
                        .value_to_css_string(PrinterOptions::default())
                        .unwrap_or_default();
                    (raw_name, val)
                }
                Property::Unparsed(unparsed) => {
                    let name = unparsed.property_id.name().to_ascii_lowercase();
                    let val = prop
                        .value_to_css_string(PrinterOptions::default())
                        .unwrap_or_default();
                    if val.trim().is_empty() {
                        out.diagnostics.push(CssDiagnostic {
                            line: rule_line,
                            column: rule_column,
                            message: format!("Empty value for property '{name}'"),
                            severity: DiagnosticSeverity::Error,
                        });
                        continue;
                    }
                    (name, val)
                }
                Property::All(_) => {
                    let val = prop
                        .value_to_css_string(PrinterOptions::default())
                        .unwrap_or_default();
                    ("all".to_string(), val)
                }
                other => {
                    let name = other.property_id().name().to_ascii_lowercase();
                    let val = other
                        .value_to_css_string(PrinterOptions::default())
                        .unwrap_or_default();
                    (name, val)
                }
            };

            if !name.starts_with("--") && value.trim().is_empty() {
                out.diagnostics.push(CssDiagnostic {
                    line: rule_line,
                    column: rule_column,
                    message: format!("Empty value for property '{name}'"),
                    severity: DiagnosticSeverity::Error,
                });
                continue;
            }

            decls.push(RawDeclaration {
                name,
                value: value.trim().to_string(),
                important,
                line: rule_line,
                column: rule_column,
            });
        }
    }
    decls
}

/// Inspects a `@media` query list for `prefers-color-scheme: dark` or `light`.
fn detect_media_theme(list: &MediaList<'_>) -> Option<ThemeMode> {
    let mut found: Option<ThemeMode> = None;
    for mq in &list.media_queries {
        let negated = matches!(mq.qualifier, Some(Qualifier::Not));
        if let Some(cond) = &mq.condition {
            if let Some(mode) = detect_condition_theme(cond, negated) {
                match found {
                    None => found = Some(mode),
                    Some(prev) if prev == mode => {}
                    Some(_) => return None,
                }
            }
        }
    }
    found
}

fn detect_condition_theme(cond: &MediaCondition<'_>, negated: bool) -> Option<ThemeMode> {
    match cond {
        MediaCondition::Feature(QueryFeature::Plain {
            name: MediaFeatureName::Standard(MediaFeatureId::PrefersColorScheme),
            value: MediaFeatureValue::Ident(ident),
        }) => {
            let base = if ident.as_ref().eq_ignore_ascii_case("dark") {
                Some(ThemeMode::Dark)
            } else if ident.as_ref().eq_ignore_ascii_case("light") {
                Some(ThemeMode::Light)
            } else {
                None
            };
            base.map(|m| if negated { flip_theme(m) } else { m })
        }
        MediaCondition::Not(inner) => detect_condition_theme(inner, !negated),
        MediaCondition::Operation {
            operator: Operator::And,
            conditions,
        } => {
            let mut found = None;
            for c in conditions {
                if let Some(m) = detect_condition_theme(c, negated) {
                    found = Some(m);
                }
            }
            found
        }
        MediaCondition::Operation {
            operator: Operator::Or,
            conditions,
        } => {
            let mut first = None;
            for c in conditions {
                let m = detect_condition_theme(c, negated)?;
                match first {
                    None => first = Some(m),
                    Some(prev) if prev == m => {}
                    Some(_) => return None,
                }
            }
            first
        }
        _ => None,
    }
}

fn flip_theme(mode: ThemeMode) -> ThemeMode {
    match mode {
        ThemeMode::Light => ThemeMode::Dark,
        ThemeMode::Dark => ThemeMode::Light,
    }
}

/// Classifies a single selector string into `(SelectorTarget, Option<ThemeMode>, specificity)`.
fn classify_selector(raw: &str) -> (SelectorTarget, Option<ThemeMode>, u32) {
    let normalized = raw.trim();
    if normalized.is_empty() {
        return (SelectorTarget::Other, None, 0);
    }

    let lower = normalized.to_ascii_lowercase();
    // Strip spaces around attribute selector `=` for consistent matching.
    let compact = lower.replace(" = ", "=").replace('\'', "\"");

    // Check theme-root forms explicitly.
    if compact == ":root" {
        return (SelectorTarget::Root, None, 10);
    }
    if compact == ":root[data-theme=\"dark\"]"
        || compact == ":root[data-theme=dark]"
        || compact == "[data-theme=\"dark\"]"
        || compact == "[data-theme=dark]"
        || compact == ".theme-dark"
        || compact == ":root.theme-dark"
        || compact == "html.theme-dark"
    {
        return (SelectorTarget::Root, Some(ThemeMode::Dark), 20);
    }
    if compact == ":root[data-theme=\"light\"]"
        || compact == ":root[data-theme=light]"
        || compact == "[data-theme=\"light\"]"
        || compact == "[data-theme=light]"
        || compact == ".theme-light"
        || compact == ":root.theme-light"
        || compact == "html.theme-light"
    {
        return (SelectorTarget::Root, Some(ThemeMode::Light), 20);
    }

    // Handle theme-scoped descendant class rules such as `[data-theme="dark"] .card` or `.theme-dark .card`.
    let mut theme_scope = None;
    let mut tail = normalized;
    if let Some((prefix, rest)) = normalized.split_once(' ') {
        let prefix_compact = prefix
            .trim()
            .to_ascii_lowercase()
            .replace(" = ", "=")
            .replace('\'', "\"");
        if prefix_compact == ":root[data-theme=\"dark\"]"
            || prefix_compact == "[data-theme=\"dark\"]"
            || prefix_compact == ".theme-dark"
            || prefix_compact == ":root.theme-dark"
        {
            theme_scope = Some(ThemeMode::Dark);
            tail = rest.trim();
        } else if prefix_compact == ":root[data-theme=\"light\"]"
            || prefix_compact == "[data-theme=\"light\"]"
            || prefix_compact == ".theme-light"
            || prefix_compact == ":root.theme-light"
        {
            theme_scope = Some(ThemeMode::Light);
            tail = rest.trim();
        }
    }

    // Extract compound class selector (e.g. `.card-primary` or `.btn.is-active`).
    if let Some(classes) = parse_class_compound(tail) {
        let spec = (classes.len() as u32) * 10 + u32::from(theme_scope.is_some()) * 10;
        return (SelectorTarget::Classes(classes), theme_scope, spec);
    }

    (SelectorTarget::Other, theme_scope, 0)
}

fn parse_class_compound(sel: &str) -> Option<Vec<String>> {
    if !sel.starts_with('.') {
        return None;
    }
    // Reject combinators, pseudo-elements, attributes, IDs, or whitespace.
    if sel.contains([' ', '>', '+', '~', ':', '[', ']', '#', ',']) {
        return None;
    }
    let mut classes = Vec::new();
    for part in sel.split('.').skip(1) {
        if part.is_empty() {
            return None;
        }
        if !part
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
        {
            return None;
        }
        classes.push(part.to_string());
    }
    if classes.is_empty() {
        None
    } else {
        Some(classes)
    }
}

/// Checks `{ }`, `( )`, and `[ ]` balance outside strings and `/* ... */` comments,
/// emitting UTF-16 `line` (0-indexed) and `column` (1-indexed) diagnostics.
fn check_delimiter_balance(css: &str, diagnostics: &mut Vec<CssDiagnostic>) {
    let mut stack: Vec<(char, u32, u32)> = Vec::new();
    let mut line: u32 = 0;
    let mut col: u32 = 1;
    let mut chars = css.chars().peekable();
    let mut in_string: Option<char> = None;
    let mut escaped = false;
    let mut in_comment = false;

    while let Some(ch) = chars.next() {
        if in_comment {
            if ch == '*' && chars.peek() == Some(&'/') {
                chars.next();
                col = col.saturating_add(2);
                in_comment = false;
                continue;
            }
            advance_pos(ch, &mut line, &mut col);
            continue;
        }

        if let Some(quote) = in_string {
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == quote {
                in_string = None;
            }
            advance_pos(ch, &mut line, &mut col);
            continue;
        }

        if ch == '/' && chars.peek() == Some(&'*') {
            chars.next();
            col = col.saturating_add(2);
            in_comment = true;
            continue;
        }

        match ch {
            '"' | '\'' => in_string = Some(ch),
            '{' | '(' | '[' => stack.push((ch, line, col)),
            '}' | ')' | ']' => {
                let expected_open = match ch {
                    '}' => '{',
                    ')' => '(',
                    ']' => '[',
                    _ => unreachable!(),
                };
                if let Some((open, _, _)) = stack.last().copied() {
                    if open == expected_open {
                        stack.pop();
                    } else {
                        diagnostics.push(CssDiagnostic {
                            line,
                            column: col,
                            message: format!("Mismatched closing delimiter '{ch}'"),
                            severity: DiagnosticSeverity::Error,
                        });
                    }
                } else {
                    diagnostics.push(CssDiagnostic {
                        line,
                        column: col,
                        message: format!("Unexpected closing delimiter '{ch}'"),
                        severity: DiagnosticSeverity::Error,
                    });
                }
            }
            _ => {}
        }

        advance_pos(ch, &mut line, &mut col);
    }

    if in_comment {
        diagnostics.push(CssDiagnostic {
            line,
            column: col,
            message: "Unclosed block comment".to_string(),
            severity: DiagnosticSeverity::Error,
        });
    }
    if in_string.is_some() {
        diagnostics.push(CssDiagnostic {
            line,
            column: col,
            message: "Unclosed string literal".to_string(),
            severity: DiagnosticSeverity::Error,
        });
    }
    for (open, open_line, open_col) in stack {
        diagnostics.push(CssDiagnostic {
            line: open_line,
            column: open_col,
            message: format!("Unclosed delimiter '{open}'"),
            severity: DiagnosticSeverity::Error,
        });
    }
}

fn advance_pos(ch: char, line: &mut u32, col: &mut u32) {
    if ch == '\n' {
        *line = line.saturating_add(1);
        *col = 1;
    } else if ch != '\r' {
        *col = col.saturating_add(ch.len_utf16() as u32);
    }
}
