//! Value translation helpers wrapping `lightningcss` color parsing plus
//! `var()` expansion, CSS math evaluation (`calc`, `clamp`, `min`, `max`, `round`),
//! lengths, shadows, filters, and grid tracks.
//!
//! No `lightningcss` types are exposed publicly outside `worx-style`.

use crate::ThemeMode;
use lightningcss::traits::Parse;
use lightningcss::values::color::{CssColor, RGBA};
use std::collections::BTreeMap;
use worx_core::{Edges, GridTrack, LayerEffect, SizingRule};

const MAX_VAR_DEPTH: usize = 32;
const MAX_MATH_DEPTH: usize = 32;
const MAX_GRID_REPEAT: usize = 64;
const DEFAULT_REM_PX: f32 = 16.0;
const DEFAULT_VIEWPORT_WIDTH: f32 = 1280.0;
const DEFAULT_VIEWPORT_HEIGHT: f32 = 800.0;

/// Result of expanding `var()` references in a CSS property value.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct VarExpansion {
    pub(crate) value: String,
    /// First token referenced directly by the property value (normalized with leading `--`).
    pub(crate) primary_token: Option<String>,
    /// True if a cycle or unresolved token without fallback was encountered.
    pub(crate) had_unresolved: bool,
}

/// Normalizes a CSS custom property token name to always start with `--`.
pub(crate) fn normalize_token_name(name: &str) -> String {
    let trimmed = name.trim();
    if trimmed.starts_with("--") {
        trimmed.to_string()
    } else {
        format!("--{trimmed}")
    }
}

/// Extracts all direct `var(--token...)` names referenced in a raw CSS value string.
pub(crate) fn extract_var_refs(raw: &str) -> Vec<String> {
    let mut refs = Vec::new();
    let bytes = raw.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if starts_with_var_call(raw, i) {
            let start_args = i + 4;
            if let Some(end_paren) = find_matching_paren(raw, start_args - 1) {
                let inner = &raw[start_args..end_paren];
                let (name, fallback) = split_top_level_comma(inner);
                let trimmed = name.trim();
                if trimmed.starts_with("--") && !refs.iter().any(|r| r == trimmed) {
                    refs.push(trimmed.to_string());
                }
                if let Some(fb) = fallback {
                    for nested in extract_var_refs(fb) {
                        if !refs.iter().any(|r| r == &nested) {
                            refs.push(nested);
                        }
                    }
                }
                i = end_paren + 1;
                continue;
            }
        }
        i += raw[i..].chars().next().map_or(1, char::len_utf8);
    }
    refs
}

/// Expands `var(--token[, fallback])` calls recursively with cycle protection.
pub(crate) fn expand_vars(raw: &str, token_table: &BTreeMap<String, String>) -> VarExpansion {
    let mut stack = Vec::new();
    let mut primary_token = None;
    let mut had_unresolved = false;
    let value = expand_vars_inner(
        raw,
        token_table,
        &mut stack,
        &mut primary_token,
        &mut had_unresolved,
        0,
    );
    VarExpansion {
        value,
        primary_token,
        had_unresolved,
    }
}

fn expand_vars_inner(
    input: &str,
    token_table: &BTreeMap<String, String>,
    stack: &mut Vec<String>,
    primary_token: &mut Option<String>,
    had_unresolved: &mut bool,
    depth: usize,
) -> String {
    if depth > MAX_VAR_DEPTH {
        *had_unresolved = true;
        return String::new();
    }

    let mut out = String::with_capacity(input.len());
    let mut i = 0;
    while i < input.len() {
        if starts_with_var_call(input, i) {
            let open_paren = i + 3;
            if let Some(close_paren) = find_matching_paren(input, open_paren) {
                let inner = &input[open_paren + 1..close_paren];
                let (name_raw, fallback_raw) = split_top_level_comma(inner);
                let token_name = name_raw.trim();

                if primary_token.is_none() && token_name.starts_with("--") {
                    *primary_token = Some(token_name.to_string());
                }

                let is_cycle = stack.iter().any(|s| s == token_name);
                if token_name.starts_with("--") && !is_cycle {
                    if let Some(token_val) = token_table.get(token_name) {
                        stack.push(token_name.to_string());
                        let resolved = expand_vars_inner(
                            token_val,
                            token_table,
                            stack,
                            primary_token,
                            had_unresolved,
                            depth + 1,
                        );
                        stack.pop();
                        out.push_str(&resolved);
                        i = close_paren + 1;
                        continue;
                    }
                }

                // Cycle or missing token: fall back if provided.
                if let Some(fb) = fallback_raw {
                    let resolved_fb = expand_vars_inner(
                        fb.trim(),
                        token_table,
                        stack,
                        primary_token,
                        had_unresolved,
                        depth + 1,
                    );
                    out.push_str(&resolved_fb);
                } else {
                    *had_unresolved = true;
                }
                i = close_paren + 1;
                continue;
            }
        }

        if let Some(ch) = input[i..].chars().next() {
            out.push(ch);
            i += ch.len_utf8();
        } else {
            break;
        }
    }
    out
}

fn starts_with_var_call(s: &str, idx: usize) -> bool {
    if !s.is_char_boundary(idx) {
        return false;
    }
    let slice = &s[idx..];
    if slice.len() < 4 {
        return false;
    }
    let bytes = slice.as_bytes();
    if !(bytes[0].eq_ignore_ascii_case(&b'v')
        && bytes[1].eq_ignore_ascii_case(&b'a')
        && bytes[2].eq_ignore_ascii_case(&b'r')
        && bytes[3] == b'(')
    {
        return false;
    }
    // Ensure `var(` is not a suffix of an identifier like `myvar(`.
    if idx > 0 {
        if let Some(prev) = s[..idx].chars().next_back() {
            if prev.is_ascii_alphanumeric() || prev == '-' || prev == '_' {
                return false;
            }
        }
    }
    true
}

pub(crate) fn find_matching_paren(s: &str, open_idx: usize) -> Option<usize> {
    let mut depth = 0usize;
    let mut in_string: Option<char> = None;
    let mut escaped = false;
    for (offset, ch) in s[open_idx..].char_indices() {
        if let Some(quote) = in_string {
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == quote {
                in_string = None;
            }
            continue;
        }
        match ch {
            '"' | '\'' => in_string = Some(ch),
            '(' => depth += 1,
            ')' => {
                depth = depth.saturating_sub(1);
                if depth == 0 {
                    return Some(open_idx + offset);
                }
            }
            _ => {}
        }
    }
    None
}

pub(crate) fn split_top_level_comma(s: &str) -> (&str, Option<&str>) {
    let mut depth = 0usize;
    let mut in_string: Option<char> = None;
    let mut escaped = false;
    for (idx, ch) in s.char_indices() {
        if let Some(quote) = in_string {
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == quote {
                in_string = None;
            }
            continue;
        }
        match ch {
            '"' | '\'' => in_string = Some(ch),
            '(' | '[' => depth += 1,
            ')' | ']' => depth = depth.saturating_sub(1),
            ',' if depth == 0 => {
                return (&s[..idx], Some(&s[idx + 1..]));
            }
            _ => {}
        }
    }
    (s, None)
}

pub(crate) fn split_top_level_commas(s: &str) -> Vec<&str> {
    let mut parts = Vec::new();
    let mut rest = s;
    loop {
        let (head, tail) = split_top_level_comma(rest);
        let trimmed = head.trim();
        if !trimmed.is_empty() {
            parts.push(trimmed);
        }
        match tail {
            Some(next) => rest = next,
            None => break,
        }
    }
    parts
}

/// Splits a CSS value string on top-level whitespace (respecting parentheses and quotes).
pub(crate) fn split_top_level_whitespace(s: &str) -> Vec<&str> {
    let mut parts = Vec::new();
    let mut depth = 0usize;
    let mut in_string: Option<char> = None;
    let mut escaped = false;
    let mut token_start: Option<usize> = None;

    for (idx, ch) in s.char_indices() {
        if let Some(quote) = in_string {
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == quote {
                in_string = None;
            }
            continue;
        }
        match ch {
            '"' | '\'' => {
                if token_start.is_none() {
                    token_start = Some(idx);
                }
                in_string = Some(ch);
            }
            '(' | '[' => {
                if token_start.is_none() {
                    token_start = Some(idx);
                }
                depth += 1;
            }
            ')' | ']' => {
                depth = depth.saturating_sub(1);
            }
            c if c.is_ascii_whitespace() && depth == 0 => {
                if let Some(start) = token_start.take() {
                    parts.push(&s[start..idx]);
                }
            }
            _ => {
                if token_start.is_none() {
                    token_start = Some(idx);
                }
            }
        }
    }
    if let Some(start) = token_start {
        parts.push(&s[start..]);
    }
    parts
}

/// Parses a CSS color value (hex, rgb/rgba, hsl/hsla, oklch, color-mix, display-p3,
/// light-dark, named colors, transparent, currentColor) into packed `0xAARRGGBB`.
pub(crate) fn parse_color_argb(
    raw: &str,
    theme_mode: ThemeMode,
    current_color: Option<u32>,
) -> Option<u32> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.eq_ignore_ascii_case("none") || trimmed.eq_ignore_ascii_case("transparent") {
        return Some(0x0000_0000);
    }
    if trimmed.eq_ignore_ascii_case("currentcolor") {
        return current_color.or(Some(0xFF00_0000));
    }

    let css_color = CssColor::parse_string(trimmed).ok()?;
    css_color_to_argb(&css_color, theme_mode, current_color)
}

fn css_color_to_argb(
    color: &CssColor,
    theme_mode: ThemeMode,
    current_color: Option<u32>,
) -> Option<u32> {
    match color {
        CssColor::CurrentColor => current_color.or(Some(0xFF00_0000)),
        CssColor::LightDark(light, dark) => {
            let chosen = match theme_mode {
                ThemeMode::Light => light.as_ref(),
                ThemeMode::Dark => dark.as_ref(),
            };
            css_color_to_argb(chosen, theme_mode, current_color)
        }
        CssColor::RGBA(rgba) => Some(pack_argb(*rgba)),
        other => match other.to_rgb() {
            Ok(CssColor::RGBA(rgba)) => Some(pack_argb(rgba)),
            Ok(CssColor::LightDark(light, dark)) => {
                let chosen = match theme_mode {
                    ThemeMode::Light => light.as_ref(),
                    ThemeMode::Dark => dark.as_ref(),
                };
                css_color_to_argb(chosen, theme_mode, current_color)
            }
            _ => None,
        },
    }
}

fn pack_argb(rgba: RGBA) -> u32 {
    u32::from_be_bytes([rgba.alpha, rgba.red, rgba.green, rgba.blue])
}

/// Formats packed `0xAARRGGBB` deterministically as uppercase `#RRGGBB` or `#RRGGBBAA`.
pub(crate) fn format_argb_hex(argb: u32) -> String {
    let [a, r, g, b] = argb.to_be_bytes();
    if a == 255 {
        format!("#{r:02X}{g:02X}{b:02X}")
    } else {
        format!("#{r:02X}{g:02X}{b:02X}{a:02X}")
    }
}

/// Formats a numeric `px` value deterministically (without trailing `.0`).
pub(crate) fn format_px(val: f32) -> String {
    let rounded = (val * 100.0).round() / 100.0;
    if (rounded.fract()).abs() < 1e-4 {
        format!("{}px", rounded as i32)
    } else {
        let mut s = format!("{rounded:.2}");
        while s.ends_with('0') {
            s.pop();
        }
        if s.ends_with('.') {
            s.pop();
        }
        format!("{s}px")
    }
}

/// Parsed CSS dimension / math expression outcome.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) enum LengthValue {
    Px(f32),
    Percent(f32),
}

/// Parses a length expression supporting `px`, `dp`, `rem`, `em`, `pt`, `%`, `0`,
/// `calc(...)`, `clamp(...)`, `min(...)`, `max(...)`, and `round(...)`.
pub(crate) fn parse_length(raw: &str, em_base: f32) -> Option<LengthValue> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("calc(")
        || lower.starts_with("clamp(")
        || lower.starts_with("min(")
        || lower.starts_with("max(")
        || lower.starts_with("round(")
    {
        let mut parser = MathParser::new(trimmed, em_base);
        let val = parser.parse_expr(0)?;
        parser.skip_ws();
        if !parser.is_eof() || !val.is_finite() {
            return None;
        }
        return Some(LengthValue::Px(val));
    }
    parse_single_dimension(trimmed, em_base)
}

/// Resolves a CSS length to logical pixels (`px`/`dp`), rejecting percentages unless `percent_basis` is provided.
pub(crate) fn parse_length_px(raw: &str, em_base: f32, percent_basis: Option<f32>) -> Option<f32> {
    match parse_length(raw, em_base)? {
        LengthValue::Px(v) if v.is_finite() => Some(v),
        LengthValue::Percent(p) => percent_basis
            .map(|b| b * p / 100.0)
            .filter(|v| v.is_finite()),
        LengthValue::Px(_) => None,
    }
}

/// Parses a CSS sizing value (`width`, `height`) into `SizingRule`.
pub(crate) fn parse_sizing_rule(raw: &str, em_base: f32) -> Option<SizingRule> {
    let trimmed = raw.trim();
    let lower = trimmed.to_ascii_lowercase();
    match lower.as_str() {
        "auto" | "fit-content" | "max-content" | "min-content" => Some(SizingRule::Hug),
        "stretch" | "-webkit-fill-available" | "fill-available" => Some(SizingRule::Fill),
        _ => match parse_length(trimmed, em_base)? {
            LengthValue::Px(v) => Some(SizingRule::Fixed { value: v.max(0.0) }),
            LengthValue::Percent(p) => Some(SizingRule::Percent { value: p.max(0.0) }),
        },
    }
}

/// Parses a CSS shorthand with 1–4 length values into `(top, right, bottom, left)`.
pub(crate) fn parse_box_edges(raw: &str, em_base: f32) -> Option<Edges> {
    let parts = split_top_level_whitespace(raw);
    if parts.is_empty() || parts.len() > 4 {
        return None;
    }
    let vals: Vec<f32> = parts
        .iter()
        .map(|p| parse_length_px(p, em_base, None))
        .collect::<Option<Vec<_>>>()?;
    let (top, right, bottom, left) = match vals.as_slice() {
        [a] => (*a, *a, *a, *a),
        [v, h] => (*v, *h, *v, *h),
        [t, h, b] => (*t, *h, *b, *h),
        [t, r, b, l] => (*t, *r, *b, *l),
        _ => return None,
    };
    Some(Edges {
        top,
        right,
        bottom,
        left,
    })
}

/// Parses a CSS `border-radius` shorthand (1–4 values, ignoring optional `/ vertical` radii).
pub(crate) fn parse_border_radius(raw: &str, em_base: f32) -> Option<[f32; 4]> {
    let horiz = raw.split('/').next()?.trim();
    let parts = split_top_level_whitespace(horiz);
    if parts.is_empty() || parts.len() > 4 {
        return None;
    }
    let vals: Vec<f32> = parts
        .iter()
        .map(|p| parse_length_px(p, em_base, Some(0.0)).map(|v| v.max(0.0)))
        .collect::<Option<Vec<_>>>()?;
    let arr = match vals.as_slice() {
        [a] => [*a, *a, *a, *a],
        [tl_br, tr_bl] => [*tl_br, *tr_bl, *tl_br, *tr_bl],
        [tl, tr_bl, br] => [*tl, *tr_bl, *br, *tr_bl],
        [tl, tr, br, bl] => [*tl, *tr, *br, *bl],
        _ => return None,
    };
    Some(arr)
}

/// Parses a CSS `opacity` value (`0.0..=1.0` or percentage).
pub(crate) fn parse_opacity(raw: &str) -> Option<f32> {
    let trimmed = raw.trim();
    if let Some(pct) = trimmed.strip_suffix('%') {
        let v = pct.trim().parse::<f32>().ok()?;
        v.is_finite().then(|| (v / 100.0).clamp(0.0, 1.0))
    } else {
        let v = trimmed.parse::<f32>().ok()?;
        v.is_finite().then(|| v.clamp(0.0, 1.0))
    }
}

/// Parses a CSS `font-weight` (`100..=900` or `normal`/`bold`/`lighter`/`bolder`).
pub(crate) fn parse_font_weight(raw: &str) -> Option<u16> {
    let lower = raw.trim().to_ascii_lowercase();
    match lower.as_str() {
        "normal" => Some(400),
        "bold" | "bolder" => Some(700),
        "lighter" => Some(300),
        _ => {
            let v = lower.parse::<f32>().ok()?;
            v.is_finite().then(|| v.round().clamp(1.0, 1000.0) as u16)
        }
    }
}

/// Parses a CSS `font-size` value to pixels.
pub(crate) fn parse_font_size(raw: &str, em_base: f32) -> Option<f32> {
    let lower = raw.trim().to_ascii_lowercase();
    match lower.as_str() {
        "xx-small" => Some(9.0),
        "x-small" => Some(10.0),
        "small" => Some(13.0),
        "medium" => Some(16.0),
        "large" => Some(18.0),
        "x-large" => Some(24.0),
        "xx-large" => Some(32.0),
        _ => parse_length_px(raw, em_base, Some(em_base)).map(|v| v.max(0.0)),
    }
}

/// Parses a CSS `line-height` into a font-size multiplier (matching `TextData::line_height`).
pub(crate) fn parse_line_height(raw: &str, font_size: f32) -> Option<f32> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("normal") {
        return Some(1.4);
    }
    if let Ok(mult) = trimmed.parse::<f32>() {
        if mult.is_finite() && mult >= 0.0 {
            return Some(mult);
        }
    }
    if let Some(pct) = trimmed.strip_suffix('%') {
        let v = pct.trim().parse::<f32>().ok()?;
        if v.is_finite() && v >= 0.0 {
            return Some(v / 100.0);
        }
    }
    let px = parse_length_px(trimmed, font_size, None)?;
    if px >= 0.0 && font_size > 0.0 {
        Some(px / font_size)
    } else {
        None
    }
}

/// Parses a CSS `box-shadow` list into `LayerEffect::DropShadow` / `LayerEffect::InnerShadow`.
pub(crate) fn parse_box_shadow(
    raw: &str,
    theme_mode: ThemeMode,
    current_color: Option<u32>,
    em_base: f32,
) -> Option<Vec<LayerEffect>> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("none") {
        return Some(Vec::new());
    }
    let mut effects = Vec::new();
    for layer in split_top_level_commas(trimmed) {
        let tokens = split_top_level_whitespace(layer);
        if tokens.is_empty() {
            return None;
        }
        let mut inset = false;
        let mut lengths = Vec::new();
        let mut color_argb: Option<u32> = None;

        for tok in tokens {
            if tok.eq_ignore_ascii_case("inset") {
                inset = true;
            } else if let Some(len) = parse_length_px(tok, em_base, None) {
                lengths.push(len);
            } else {
                let c = parse_color_argb(tok, theme_mode, current_color)?;
                if color_argb.is_some() {
                    return None;
                }
                color_argb = Some(c);
            }
        }

        if lengths.len() < 2 || lengths.len() > 4 {
            return None;
        }
        let dx = lengths[0];
        let dy = lengths[1];
        let blur = lengths.get(2).copied().unwrap_or(0.0).max(0.0);
        let spread = lengths.get(3).copied().unwrap_or(0.0);
        let color = color_argb.unwrap_or_else(|| current_color.unwrap_or(0xFF00_0000));

        if inset {
            effects.push(LayerEffect::InnerShadow {
                dx,
                dy,
                blur,
                spread,
                color_argb: color,
            });
        } else {
            effects.push(LayerEffect::DropShadow {
                dx,
                dy,
                blur,
                spread,
                color_argb: color,
            });
        }
    }
    Some(effects)
}

/// Parses CSS `filter` declarations. Returns `(blur_effects, unpreviewed_funcs)`.
pub(crate) fn parse_filter_blur(raw: &str, em_base: f32) -> (Vec<LayerEffect>, Vec<String>) {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("none") || trimmed.is_empty() {
        return (Vec::new(), Vec::new());
    }
    let mut effects = Vec::new();
    let mut unpreviewed = Vec::new();
    for part in split_top_level_whitespace(trimmed) {
        if let Some(open) = part.find('(') {
            if let Some(close) = find_matching_paren(part, open) {
                let fn_name = part[..open].trim().to_ascii_lowercase();
                let arg = part[open + 1..close].trim();
                if fn_name == "blur" {
                    if let Some(radius) = parse_length_px(arg, em_base, None) {
                        effects.push(LayerEffect::GaussianBlur {
                            radius: radius.max(0.0),
                        });
                        continue;
                    }
                }
            }
        }
        unpreviewed.push(part.to_string());
    }
    (effects, unpreviewed)
}

/// Parses CSS Grid `grid-template-columns` / `grid-template-rows` tracks.
pub(crate) fn parse_grid_tracks(raw: &str, em_base: f32) -> Option<Vec<GridTrack>> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("none") || trimmed.is_empty() {
        return Some(Vec::new());
    }
    let mut tracks = Vec::new();
    for tok in split_top_level_whitespace(trimmed) {
        let lower = tok.to_ascii_lowercase();
        if lower.starts_with("repeat(") {
            if let Some(close) = find_matching_paren(tok, 6) {
                let inner = &tok[7..close];
                let (count_str, pattern_opt) = split_top_level_comma(inner);
                let pattern_str = pattern_opt?;
                let count = match count_str.trim().parse::<usize>() {
                    Ok(n) => n.min(MAX_GRID_REPEAT),
                    Err(_) => {
                        // `auto-fit` / `auto-fill`: emit one representative track so layout degrades gracefully.
                        1
                    }
                };
                let sub_tracks = parse_grid_tracks(pattern_str.trim(), em_base)?;
                for _ in 0..count {
                    if tracks.len() >= MAX_GRID_REPEAT {
                        break;
                    }
                    tracks.extend_from_slice(&sub_tracks);
                }
                continue;
            }
            return None;
        }
        if lower.starts_with("minmax(") {
            if let Some(close) = find_matching_paren(tok, 6) {
                let inner = &tok[7..close];
                let (min_str, max_opt) = split_top_level_comma(inner);
                let chosen = max_opt.unwrap_or(min_str).trim();
                tracks.push(parse_single_grid_track(chosen, em_base)?);
                continue;
            }
            return None;
        }
        tracks.push(parse_single_grid_track(tok, em_base)?);
    }
    Some(tracks)
}

fn parse_single_grid_track(raw: &str, em_base: f32) -> Option<GridTrack> {
    let trimmed = raw.trim();
    let lower = trimmed.to_ascii_lowercase();
    if lower == "auto" || lower == "min-content" || lower == "max-content" || lower == "fit-content"
    {
        return Some(GridTrack::Auto);
    }
    if let Some(fr_str) = lower.strip_suffix("fr") {
        let v = fr_str.trim().parse::<f32>().ok()?;
        return v.is_finite().then_some(GridTrack::Fr { value: v.max(0.0) });
    }
    match parse_length(trimmed, em_base)? {
        LengthValue::Px(v) => Some(GridTrack::Px { value: v.max(0.0) }),
        LengthValue::Percent(v) => Some(GridTrack::Percent { value: v.max(0.0) }),
    }
}

/// Parses a `border` shorthand (e.g. `1px solid #ccc` or `none`).
/// Returns `(Option<width_px>, Option<color_argb>, is_none_style)`.
pub(crate) fn parse_border_shorthand(
    raw: &str,
    theme_mode: ThemeMode,
    current_color: Option<u32>,
    em_base: f32,
) -> Option<(Option<f32>, Option<u32>, bool)> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("none") || trimmed.eq_ignore_ascii_case("hidden") {
        return Some((Some(0.0), None, true));
    }
    let tokens = split_top_level_whitespace(trimmed);
    if tokens.is_empty() {
        return None;
    }
    let mut width = None;
    let mut color = None;
    let mut is_none = false;

    for tok in tokens {
        let lower = tok.to_ascii_lowercase();
        match lower.as_str() {
            "none" | "hidden" => is_none = true,
            "solid" | "dashed" | "dotted" | "double" | "groove" | "ridge" | "inset" | "outset" => {}
            "thin" => width = Some(1.0),
            "medium" => width = Some(3.0),
            "thick" => width = Some(5.0),
            _ => {
                if let Some(w) = parse_length_px(tok, em_base, None) {
                    width = Some(w.max(0.0));
                } else {
                    let c = parse_color_argb(tok, theme_mode, current_color)?;
                    color = Some(c);
                }
            }
        }
    }
    if is_none {
        width = Some(0.0);
    }
    Some((width, color, is_none))
}

fn parse_single_dimension(raw: &str, em_base: f32) -> Option<LengthValue> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let split_idx = trimmed
        .find(|c: char| !(c.is_ascii_digit() || c == '.' || c == '-' || c == '+'))
        .unwrap_or(trimmed.len());
    let num_str = &trimmed[..split_idx];
    let unit = trimmed[split_idx..].trim().to_ascii_lowercase();
    let num = num_str.parse::<f32>().ok()?;
    if !num.is_finite() {
        return None;
    }
    match unit.as_str() {
        "" if num == 0.0 => Some(LengthValue::Px(0.0)),
        "px" | "dp" => Some(LengthValue::Px(num)),
        "rem" => Some(LengthValue::Px(num * DEFAULT_REM_PX)),
        "em" => Some(LengthValue::Px(num * em_base)),
        "pt" => Some(LengthValue::Px(num * (96.0 / 72.0))),
        "vw" => Some(LengthValue::Px(num * (DEFAULT_VIEWPORT_WIDTH / 100.0))),
        "vh" => Some(LengthValue::Px(num * (DEFAULT_VIEWPORT_HEIGHT / 100.0))),
        "%" => Some(LengthValue::Percent(num)),
        _ => None,
    }
}

struct MathParser<'a> {
    input: &'a str,
    pos: usize,
    em_base: f32,
}

impl<'a> MathParser<'a> {
    fn new(input: &'a str, em_base: f32) -> Self {
        Self {
            input,
            pos: 0,
            em_base,
        }
    }

    fn is_eof(&self) -> bool {
        self.pos >= self.input.len()
    }

    fn skip_ws(&mut self) {
        while let Some(ch) = self.peek_char() {
            if ch.is_ascii_whitespace() {
                self.pos += ch.len_utf8();
            } else {
                break;
            }
        }
    }

    fn peek_char(&self) -> Option<char> {
        self.input[self.pos..].chars().next()
    }

    fn consume_char(&mut self, expected: char) -> bool {
        self.skip_ws();
        if self.peek_char() == Some(expected) {
            self.pos += expected.len_utf8();
            true
        } else {
            false
        }
    }

    fn parse_expr(&mut self, depth: usize) -> Option<f32> {
        if depth > MAX_MATH_DEPTH {
            return None;
        }
        let mut left = self.parse_term(depth + 1)?;
        loop {
            self.skip_ws();
            match self.peek_char() {
                Some('+') => {
                    self.pos += 1;
                    let right = self.parse_term(depth + 1)?;
                    left += right;
                }
                Some('-') => {
                    self.pos += 1;
                    let right = self.parse_term(depth + 1)?;
                    left -= right;
                }
                _ => break,
            }
        }
        left.is_finite().then_some(left)
    }

    fn parse_term(&mut self, depth: usize) -> Option<f32> {
        if depth > MAX_MATH_DEPTH {
            return None;
        }
        let mut left = self.parse_factor(depth + 1)?;
        loop {
            self.skip_ws();
            match self.peek_char() {
                Some('*') => {
                    self.pos += 1;
                    let right = self.parse_factor(depth + 1)?;
                    left *= right;
                }
                Some('/') => {
                    self.pos += 1;
                    let right = self.parse_factor(depth + 1)?;
                    if right.abs() <= f32::EPSILON {
                        return None;
                    }
                    left /= right;
                }
                _ => break,
            }
        }
        left.is_finite().then_some(left)
    }

    fn parse_factor(&mut self, depth: usize) -> Option<f32> {
        if depth > MAX_MATH_DEPTH {
            return None;
        }
        self.skip_ws();
        if self.consume_char('+') {
            return self.parse_factor(depth + 1);
        }
        if self.consume_char('-') {
            return self.parse_factor(depth + 1).map(|v| -v);
        }
        if self.consume_char('(') {
            let val = self.parse_expr(depth + 1)?;
            if !self.consume_char(')') {
                return None;
            }
            return Some(val);
        }

        // Check for math function call: calc(), clamp(), min(), max(), round()
        let start = self.pos;
        if let Some(ch) = self.peek_char() {
            if ch.is_ascii_alphabetic() {
                while let Some(c) = self.peek_char() {
                    if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                        self.pos += c.len_utf8();
                    } else {
                        break;
                    }
                }
                let ident = self.input[start..self.pos].to_ascii_lowercase();
                if self.consume_char('(') {
                    let result = match ident.as_str() {
                        "calc" => {
                            let val = self.parse_expr(depth + 1)?;
                            if !self.consume_char(')') {
                                return None;
                            }
                            val
                        }
                        "clamp" => {
                            let min_v = self.parse_expr(depth + 1)?;
                            if !self.consume_char(',') {
                                return None;
                            }
                            let pref_v = self.parse_expr(depth + 1)?;
                            if !self.consume_char(',') {
                                return None;
                            }
                            let max_v = self.parse_expr(depth + 1)?;
                            if !self.consume_char(')') {
                                return None;
                            }
                            pref_v.min(max_v).max(min_v)
                        }
                        "min" => {
                            let mut acc = self.parse_expr(depth + 1)?;
                            while self.consume_char(',') {
                                acc = acc.min(self.parse_expr(depth + 1)?);
                            }
                            if !self.consume_char(')') {
                                return None;
                            }
                            acc
                        }
                        "max" => {
                            let mut acc = self.parse_expr(depth + 1)?;
                            while self.consume_char(',') {
                                acc = acc.max(self.parse_expr(depth + 1)?);
                            }
                            if !self.consume_char(')') {
                                return None;
                            }
                            acc
                        }
                        "round" => {
                            // Support round([strategy,] val, step) and round(val)
                            let first = self.parse_expr(depth + 1)?;
                            if self.consume_char(',') {
                                let step = self.parse_expr(depth + 1)?;
                                if !self.consume_char(')') || step.abs() <= f32::EPSILON {
                                    return None;
                                }
                                (first / step).round() * step
                            } else {
                                if !self.consume_char(')') {
                                    return None;
                                }
                                first.round()
                            }
                        }
                        _ => return None,
                    };
                    return result.is_finite().then_some(result);
                }
                return None;
            }
        }

        // Number with optional unit (unitless numbers allowed inside calc for `*` / `/`).
        let num_start = self.pos;
        let mut saw_digit = false;
        let mut saw_dot = false;
        while let Some(c) = self.peek_char() {
            if c.is_ascii_digit() {
                saw_digit = true;
                self.pos += 1;
            } else if c == '.' && !saw_dot {
                saw_dot = true;
                self.pos += 1;
            } else {
                break;
            }
        }
        if !saw_digit {
            return None;
        }
        let num = self.input[num_start..self.pos].parse::<f32>().ok()?;
        let unit_start = self.pos;
        while let Some(c) = self.peek_char() {
            if c.is_ascii_alphabetic() || c == '%' {
                self.pos += c.len_utf8();
            } else {
                break;
            }
        }
        let unit = self.input[unit_start..self.pos].to_ascii_lowercase();
        let val = match unit.as_str() {
            "" | "px" | "dp" => num,
            "rem" => num * DEFAULT_REM_PX,
            "em" => num * self.em_base,
            "pt" => num * (96.0 / 72.0),
            "vw" => num * (DEFAULT_VIEWPORT_WIDTH / 100.0),
            "vh" => num * (DEFAULT_VIEWPORT_HEIGHT / 100.0),
            "%" => num,
            _ => return None,
        };
        val.is_finite().then_some(val)
    }
}
