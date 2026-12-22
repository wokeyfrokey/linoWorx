//! Style cascade application onto `worx_core::Scene` and deterministic token auditing.

use crate::parser::{ParsedRule, RawDeclaration, SelectorTarget};
use crate::values::{
    expand_vars, format_argb_hex, format_px, parse_border_radius, parse_border_shorthand,
    parse_box_edges, parse_box_shadow, parse_color_argb, parse_filter_blur, parse_font_size,
    parse_font_weight, parse_grid_tracks, parse_length_px, parse_line_height, parse_opacity,
    parse_sizing_rule, split_top_level_whitespace,
};
use crate::{CssDiagnostic, DiagnosticSeverity, ThemeMode, TokenAuditFinding};
use std::collections::{BTreeMap, BTreeSet};
use worx_core::{
    AlignKind, DirtyFlags, DisplayMode, FlexDirectionKind, FlexWrapKind, JustifyContentKind,
    LayoutSpec, NodeId, PositionMode, ResolvedStyle, Scene,
};

const DEFAULT_EM_PX: f32 = 16.0;
const UNPREVIEWED_MSG: &str = "Preserved for OpenCode export — not previewed on canvas";

/// Parses `WarmNode.css_class` into normalized class tokens (stripping optional leading `.`).
pub(crate) fn node_classes(css_class: Option<&str>) -> BTreeSet<String> {
    let mut set = BTreeSet::new();
    let Some(raw) = css_class else {
        return set;
    };
    for tok in raw.split_ascii_whitespace() {
        let stripped = tok.trim_start_matches('.');
        if !stripped.is_empty() {
            set.insert(stripped.to_string());
        }
    }
    set
}

#[derive(Clone, Debug)]
struct EffectiveDecl {
    value: String,
    important: bool,
    from_inline: bool,
}

/// Validates declarations inside stylesheet rules that match the active theme so invalid values
/// for known properties produce `Error` diagnostics (preventing canvas blanking during typing)
/// and preserved-but-unpreviewed properties emit deduplicated `Warning` diagnostics.
pub(crate) fn inspect_rule_diagnostics(
    rules: &[ParsedRule],
    theme_mode: ThemeMode,
    resolved_tokens: &BTreeMap<String, String>,
    diagnostics: &mut Vec<CssDiagnostic>,
) {
    let mut warned_keys: BTreeSet<(u32, u32, String)> = BTreeSet::new();

    for rule in rules {
        if !theme_matches(rule.theme_scope, theme_mode) {
            continue;
        }
        for decl in &rule.declarations {
            let expanded = expand_vars(&decl.value, resolved_tokens);
            let value = expanded.value.trim();
            if expanded.had_unresolved && value.is_empty() {
                diagnostics.push(CssDiagnostic {
                    line: decl.line,
                    column: decl.column,
                    message: format!("Unresolved token reference for property '{}'", decl.name),
                    severity: DiagnosticSeverity::Error,
                });
                continue;
            }
            match classify_and_validate_property(&decl.name, value, theme_mode, DEFAULT_EM_PX) {
                PropertyStatus::SupportedValid => {}
                PropertyStatus::SupportedInvalid(reason) => {
                    diagnostics.push(CssDiagnostic {
                        line: decl.line,
                        column: decl.column,
                        message: format!(
                            "Invalid value '{}' for property '{}': {reason}",
                            decl.value, decl.name
                        ),
                        severity: DiagnosticSeverity::Error,
                    });
                }
                PropertyStatus::PartiallyUnpreviewed(extra) => {
                    let key = (decl.line, decl.column, decl.name.clone());
                    if warned_keys.insert(key) {
                        diagnostics.push(CssDiagnostic {
                            line: decl.line,
                            column: decl.column,
                            message: format!("{} ({extra})", UNPREVIEWED_MSG),
                            severity: DiagnosticSeverity::Warning,
                        });
                    }
                }
                PropertyStatus::Unpreviewed => {
                    let key = (decl.line, decl.column, decl.name.clone());
                    if warned_keys.insert(key) {
                        diagnostics.push(CssDiagnostic {
                            line: decl.line,
                            column: decl.column,
                            message: format!("Property '{}': {}", decl.name, UNPREVIEWED_MSG),
                            severity: DiagnosticSeverity::Warning,
                        });
                    }
                }
            }
        }
    }
}

enum PropertyStatus {
    SupportedValid,
    SupportedInvalid(&'static str),
    PartiallyUnpreviewed(String),
    Unpreviewed,
}

fn classify_and_validate_property(
    prop: &str,
    value: &str,
    theme_mode: ThemeMode,
    em_base: f32,
) -> PropertyStatus {
    if value.trim().is_empty() {
        return PropertyStatus::SupportedInvalid("empty value");
    }
    let lower = value.trim().to_ascii_lowercase();
    if matches!(lower.as_str(), "inherit" | "initial" | "unset" | "revert") {
        return PropertyStatus::SupportedValid;
    }

    match prop {
        "background-color" | "fill" | "border-color" | "stroke" | "color" => {
            if parse_color_argb(value, theme_mode, Some(0xFF00_0000)).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected color")
            }
        }
        "background" => {
            // Try plain color first; otherwise check if any token parses as color (e.g. gradient preserved).
            if parse_color_argb(value, theme_mode, Some(0xFF00_0000)).is_some() {
                PropertyStatus::SupportedValid
            } else if value.contains("gradient(") || value.contains("url(") {
                PropertyStatus::Unpreviewed
            } else {
                PropertyStatus::SupportedInvalid("expected background color or gradient")
            }
        }
        "border" => {
            if parse_border_shorthand(value, theme_mode, Some(0xFF00_0000), em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected border shorthand")
            }
        }
        "border-width"
        | "border-top-width"
        | "border-right-width"
        | "border-bottom-width"
        | "border-left-width"
        | "stroke-width" => {
            if parse_box_edges(value, em_base).is_some()
                || parse_length_px(value, em_base, None).is_some()
            {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected length")
            }
        }
        "border-style" => PropertyStatus::SupportedValid,
        "opacity" => {
            if parse_opacity(value).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected number or percentage")
            }
        }
        "border-radius" => {
            if parse_border_radius(value, em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected 1-4 length values")
            }
        }
        "border-top-left-radius"
        | "border-top-right-radius"
        | "border-bottom-right-radius"
        | "border-bottom-left-radius" => {
            if parse_length_px(
                split_top_level_whitespace(value)
                    .first()
                    .copied()
                    .unwrap_or(""),
                em_base,
                Some(0.0),
            )
            .is_some()
            {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected length")
            }
        }
        "font-family" => PropertyStatus::SupportedValid,
        "font-size" => {
            if parse_font_size(value, em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected font size")
            }
        }
        "font-weight" => {
            if parse_font_weight(value).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected font weight")
            }
        }
        "line-height" => {
            if parse_line_height(value, em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected number, percentage, or length")
            }
        }
        "box-shadow" => {
            if parse_box_shadow(value, theme_mode, Some(0xFF00_0000), em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected box-shadow syntax")
            }
        }
        "filter" => {
            let (effects, unpreviewed) = parse_filter_blur(value, em_base);
            if !unpreviewed.is_empty() {
                PropertyStatus::PartiallyUnpreviewed(unpreviewed.join(" "))
            } else if effects.is_empty() && !lower.eq_ignore_ascii_case("none") {
                PropertyStatus::SupportedInvalid("expected filter function")
            } else {
                PropertyStatus::SupportedValid
            }
        }
        "display" => match lower.as_str() {
            "flex" | "inline-flex" | "grid" | "inline-grid" | "block" | "inline-block" | "none" => {
                PropertyStatus::SupportedValid
            }
            _ => PropertyStatus::Unpreviewed,
        },
        "flex-direction" => match lower.as_str() {
            "row" | "column" | "row-reverse" | "column-reverse" => PropertyStatus::SupportedValid,
            _ => PropertyStatus::SupportedInvalid("expected flex-direction keyword"),
        },
        "flex-wrap" => match lower.as_str() {
            "nowrap" | "wrap" | "wrap-reverse" => PropertyStatus::SupportedValid,
            _ => PropertyStatus::SupportedInvalid("expected flex-wrap keyword"),
        },
        "justify-content" => {
            if parse_justify_content(value).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected justify-content keyword")
            }
        }
        "align-items" | "align-self" => {
            if parse_align(value).is_some() || lower == "auto" {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected alignment keyword")
            }
        }
        "place-items" | "place-content" => PropertyStatus::SupportedValid,
        "flex-grow" | "flex-shrink" => {
            if value.parse::<f32>().ok().is_some_and(f32::is_finite) {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected number")
            }
        }
        "flex" => PropertyStatus::SupportedValid,
        "width" | "height" => {
            if parse_sizing_rule(value, em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected size")
            }
        }
        "min-width" | "max-width" | "min-height" | "max-height" | "top" | "right" | "bottom"
        | "left" => {
            if matches!(lower.as_str(), "none" | "auto")
                || parse_length_px(value, em_base, None).is_some()
            {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected length or auto/none")
            }
        }
        "padding" | "margin" | "inset" => {
            if parse_box_edges(value, em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected 1-4 length values")
            }
        }
        "padding-top"
        | "padding-right"
        | "padding-bottom"
        | "padding-left"
        | "padding-inline-start"
        | "padding-inline-end"
        | "padding-block-start"
        | "padding-block-end"
        | "margin-top"
        | "margin-right"
        | "margin-bottom"
        | "margin-left"
        | "margin-inline-start"
        | "margin-inline-end"
        | "margin-block-start"
        | "margin-block-end"
        | "row-gap"
        | "column-gap"
        | "grid-row-gap"
        | "grid-column-gap" => {
            if lower == "auto"
                || lower == "normal"
                || parse_length_px(value, em_base, None).is_some()
            {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected length")
            }
        }
        "padding-inline" | "padding-block" | "margin-inline" | "margin-block" | "gap"
        | "grid-gap" => {
            let parts = split_top_level_whitespace(value);
            if !parts.is_empty()
                && parts.len() <= 2
                && parts.iter().all(|p| {
                    p.eq_ignore_ascii_case("auto")
                        || p.eq_ignore_ascii_case("normal")
                        || parse_length_px(p, em_base, None).is_some()
                })
            {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected 1-2 length values")
            }
        }
        "position" => match lower.as_str() {
            "static" | "relative" | "absolute" | "fixed" => PropertyStatus::SupportedValid,
            _ => PropertyStatus::Unpreviewed,
        },
        "grid-template-columns" | "grid-template-rows" => {
            if parse_grid_tracks(value, em_base).is_some() {
                PropertyStatus::SupportedValid
            } else {
                PropertyStatus::SupportedInvalid("expected grid track list")
            }
        }
        _ => PropertyStatus::Unpreviewed,
    }
}

fn theme_matches(scope: Option<ThemeMode>, active: ThemeMode) -> bool {
    match scope {
        None => true,
        Some(s) => s == active,
    }
}

/// Applies cascaded stylesheet rules + `WarmNode.inline_style` across all nodes in `scene`.
/// Returns `(styled_node_ids, inline_warnings)`.
pub(crate) fn apply_styles_to_scene(
    rules: &[ParsedRule],
    theme_mode: ThemeMode,
    resolved_tokens: &BTreeMap<String, String>,
    previously_styled: &BTreeSet<NodeId>,
    scene: &mut Scene,
) -> (BTreeSet<NodeId>, Vec<CssDiagnostic>) {
    let mut newly_styled = BTreeSet::new();
    let mut inline_diagnostics = Vec::new();
    let node_ids: Vec<NodeId> = scene.iter_node_ids().collect();

    for node_id in node_ids {
        let Some(key) = scene.key_for_id(node_id) else {
            continue;
        };
        let (classes, inline_style, old_style, old_layout, old_opacity) = {
            let Some(warm) = scene.warm.get(key) else {
                continue;
            };
            let Some(hot) = scene.hot.get(key) else {
                continue;
            };
            (
                node_classes(warm.css_class.as_deref()),
                warm.inline_style.clone(),
                warm.resolved_style.clone(),
                warm.layout.clone(),
                hot.opacity,
            )
        };

        // Gather matching rules in cascade order `(specificity, theme_bonus, source_order)`.
        let mut matching: Vec<&ParsedRule> = rules
            .iter()
            .filter(|r| {
                theme_matches(r.theme_scope, theme_mode)
                    && matches!(&r.target, SelectorTarget::Classes(req) if req.iter().all(|c| classes.contains(c)))
            })
            .collect();
        matching.sort_by_key(|r| (r.specificity, u8::from(r.theme_scope.is_some()), r.order));

        let has_style_source = !matching.is_empty() || !inline_style.is_empty();
        if !has_style_source && !previously_styled.contains(&node_id) {
            continue;
        }
        if has_style_source {
            newly_styled.insert(node_id);
        }

        // Preserve property declaration order while enforcing `!important` and inline precedence.
        let mut cascaded_order: Vec<String> = Vec::new();
        let mut cascaded: BTreeMap<String, EffectiveDecl> = BTreeMap::new();

        for rule in matching {
            for decl in &rule.declarations {
                insert_effective_decl(&mut cascaded_order, &mut cascaded, decl, false);
            }
        }

        let mut inline_override_names: BTreeSet<String> = BTreeSet::new();
        for (raw_prop, raw_val) in &inline_style {
            let prop = raw_prop.trim().to_ascii_lowercase();
            if prop.is_empty() || prop.starts_with("--") {
                continue;
            }
            inline_override_names.insert(prop.clone());
            let decl = RawDeclaration {
                name: prop,
                value: raw_val.trim().to_string(),
                important: false,
                line: 0,
                column: 1,
            };
            insert_effective_decl(&mut cascaded_order, &mut cascaded, &decl, true);
        }

        let mut new_style = ResolvedStyle::default();
        let mut new_layout = old_layout.clone();
        let mut em_base = DEFAULT_EM_PX;

        // First pass: resolve `color` and `font-size` so `currentColor` and `em` have accurate values.
        if let Some(c_decl) = cascaded.get("color") {
            let exp = expand_vars(&c_decl.value, resolved_tokens);
            if let Some(tok) = exp.primary_token {
                new_style.token_bindings.insert("color".to_string(), tok);
            }
            if let Some(argb) = parse_color_argb(&exp.value, theme_mode, None) {
                new_style.color_argb = Some(argb);
            }
        }
        if let Some(fs_decl) = cascaded.get("font-size") {
            let exp = expand_vars(&fs_decl.value, resolved_tokens);
            if let Some(tok) = exp.primary_token {
                new_style
                    .token_bindings
                    .insert("font-size".to_string(), tok);
            }
            if let Some(sz) = parse_font_size(&exp.value, DEFAULT_EM_PX) {
                new_style.font_size = Some(sz);
                em_base = sz.max(1.0);
            }
        }

        for prop in &cascaded_order {
            let Some(decl) = cascaded.get(prop) else {
                continue;
            };
            let exp = expand_vars(&decl.value, resolved_tokens);
            if let Some(tok) = exp.primary_token.clone() {
                new_style.token_bindings.insert(prop.clone(), tok);
            }
            let val = exp.value.trim();
            if val.is_empty() {
                continue;
            }
            let current_color = new_style.color_argb;

            let unpreviewed = apply_single_property(
                prop,
                val,
                theme_mode,
                current_color,
                em_base,
                &mut new_style,
                &mut new_layout,
            );
            if unpreviewed {
                new_style
                    .unpreviewed_properties
                    .insert(prop.clone(), decl.value.clone());
                if decl.from_inline {
                    inline_diagnostics.push(CssDiagnostic {
                        line: 0,
                        column: 1,
                        message: format!("Inline property '{}': {}", prop, UNPREVIEWED_MSG),
                        severity: DiagnosticSeverity::Warning,
                    });
                }
            }
        }

        new_style.inline_overrides = inline_override_names.into_iter().collect();

        let new_opacity = new_style.opacity;
        let changed = new_style != old_style
            || new_layout != old_layout
            || (new_opacity - old_opacity).abs() > f32::EPSILON;

        if changed {
            if let Some(warm) = scene.warm.get_mut(key) {
                warm.resolved_style = new_style;
                warm.layout = new_layout;
            }
            if let Some(hot) = scene.hot.get_mut(key) {
                hot.opacity = new_opacity;
                hot.dirty.insert(
                    DirtyFlags::STYLE
                        .union(DirtyFlags::LAYOUT)
                        .union(DirtyFlags::PAINT),
                );
            }
        }
    }

    (newly_styled, inline_diagnostics)
}

fn insert_effective_decl(
    order: &mut Vec<String>,
    map: &mut BTreeMap<String, EffectiveDecl>,
    decl: &RawDeclaration,
    from_inline: bool,
) {
    let incoming = EffectiveDecl {
        value: decl.value.clone(),
        important: decl.important,
        from_inline,
    };
    match map.get(&decl.name) {
        Some(existing) if existing.important && !incoming.important && !from_inline => {}
        Some(existing) if existing.important && !incoming.important && from_inline => {
            // Inline normal does not beat stylesheet !important in standard CSS cascade.
        }
        Some(_) => {
            map.insert(decl.name.clone(), incoming);
        }
        None => {
            order.push(decl.name.clone());
            map.insert(decl.name.clone(), incoming);
        }
    }
}

/// Applies one resolved property onto `style` / `layout`. Returns `true` if unpreviewed/partial.
fn apply_single_property(
    prop: &str,
    val: &str,
    theme_mode: ThemeMode,
    current_color: Option<u32>,
    em_base: f32,
    style: &mut ResolvedStyle,
    layout: &mut LayoutSpec,
) -> bool {
    match prop {
        "background-color" | "fill" => {
            if let Some(c) = parse_color_argb(val, theme_mode, current_color) {
                style.fill_argb = Some(c);
            }
        }
        "background" => {
            if let Some(c) = parse_color_argb(val, theme_mode, current_color) {
                style.fill_argb = Some(c);
            } else {
                return true;
            }
        }
        "border-color" | "stroke" => {
            if let Some(c) = parse_color_argb(val, theme_mode, current_color) {
                style.stroke_argb = Some(c);
            }
        }
        "border" => {
            if let Some((w, c, _)) = parse_border_shorthand(val, theme_mode, current_color, em_base)
            {
                if let Some(width) = w {
                    style.stroke_width = width;
                }
                if let Some(color) = c {
                    style.stroke_argb = Some(color);
                }
            }
        }
        "border-width"
        | "border-top-width"
        | "border-right-width"
        | "border-bottom-width"
        | "border-left-width"
        | "stroke-width" => {
            if let Some(edges) = parse_box_edges(val, em_base) {
                style.stroke_width = edges.top.max(0.0);
            } else if let Some(w) = parse_length_px(val, em_base, None) {
                style.stroke_width = w.max(0.0);
            }
        }
        "border-style" => {
            if val.eq_ignore_ascii_case("none") || val.eq_ignore_ascii_case("hidden") {
                style.stroke_width = 0.0;
            }
        }
        "opacity" => {
            if let Some(op) = parse_opacity(val) {
                style.opacity = op;
            }
        }
        "border-radius" => {
            if let Some(radii) = parse_border_radius(val, em_base) {
                style.corner_radii = radii;
            }
        }
        "border-top-left-radius" => {
            if let Some(r) = first_radius(val, em_base) {
                style.corner_radii[0] = r;
            }
        }
        "border-top-right-radius" => {
            if let Some(r) = first_radius(val, em_base) {
                style.corner_radii[1] = r;
            }
        }
        "border-bottom-right-radius" => {
            if let Some(r) = first_radius(val, em_base) {
                style.corner_radii[2] = r;
            }
        }
        "border-bottom-left-radius" => {
            if let Some(r) = first_radius(val, em_base) {
                style.corner_radii[3] = r;
            }
        }
        "color" => {
            if let Some(c) = parse_color_argb(val, theme_mode, None) {
                style.color_argb = Some(c);
            }
        }
        "font-family" => {
            let trimmed = val.trim_matches(|c| c == '"' || c == '\'').to_string();
            style.font_family = Some(trimmed);
        }
        "font-size" => {
            if let Some(sz) = parse_font_size(val, DEFAULT_EM_PX) {
                style.font_size = Some(sz);
            }
        }
        "font-weight" => {
            if let Some(w) = parse_font_weight(val) {
                style.font_weight = Some(w);
            }
        }
        "line-height" => {
            if let Some(lh) = parse_line_height(val, em_base) {
                style.line_height = Some(lh);
            }
        }
        "box-shadow" => {
            if let Some(shadows) = parse_box_shadow(val, theme_mode, current_color, em_base) {
                style.effects.extend(shadows);
            }
        }
        "filter" => {
            let (blurs, unpreviewed) = parse_filter_blur(val, em_base);
            style.effects.extend(blurs);
            if !unpreviewed.is_empty() {
                return true;
            }
        }
        "display" => {
            let lower = val.to_ascii_lowercase();
            match lower.as_str() {
                "flex" | "inline-flex" => layout.display = DisplayMode::Flex,
                "grid" | "inline-grid" => layout.display = DisplayMode::Grid,
                "block" | "inline-block" => layout.display = DisplayMode::Block,
                "none" => layout.display = DisplayMode::None,
                _ => return true,
            }
        }
        "flex-direction" => match val.to_ascii_lowercase().as_str() {
            "row" => layout.flex_direction = FlexDirectionKind::Row,
            "column" => layout.flex_direction = FlexDirectionKind::Column,
            "row-reverse" => layout.flex_direction = FlexDirectionKind::RowReverse,
            "column-reverse" => layout.flex_direction = FlexDirectionKind::ColumnReverse,
            _ => {}
        },
        "flex-wrap" => match val.to_ascii_lowercase().as_str() {
            "nowrap" => layout.flex_wrap = FlexWrapKind::NoWrap,
            "wrap" => layout.flex_wrap = FlexWrapKind::Wrap,
            "wrap-reverse" => layout.flex_wrap = FlexWrapKind::WrapReverse,
            _ => {}
        },
        "justify-content" => {
            if let Some(jc) = parse_justify_content(val) {
                layout.justify_content = jc;
            }
        }
        "align-items" => {
            if let Some(al) = parse_align(val) {
                layout.align_items = al;
            }
        }
        "align-self" => {
            if val.eq_ignore_ascii_case("auto") {
                layout.align_self = None;
            } else if let Some(al) = parse_align(val) {
                layout.align_self = Some(al);
            }
        }
        "place-items" => {
            let parts = split_top_level_whitespace(val);
            if let Some(al) = parts.first().and_then(|p| parse_align(p)) {
                layout.align_items = al;
            }
        }
        "place-content" => {
            let parts = split_top_level_whitespace(val);
            if let Some(al) = parts.first().and_then(|p| parse_align(p)) {
                layout.align_items = al;
            }
            if let Some(jc) = parts
                .get(1)
                .or(parts.first())
                .and_then(|p| parse_justify_content(p))
            {
                layout.justify_content = jc;
            }
        }
        "flex-grow" => {
            if let Ok(v) = val.parse::<f32>() {
                if v.is_finite() {
                    layout.flex_grow = v.max(0.0);
                }
            }
        }
        "flex-shrink" => {
            if let Ok(v) = val.parse::<f32>() {
                if v.is_finite() {
                    layout.flex_shrink = v.max(0.0);
                }
            }
        }
        "flex" => apply_flex_shorthand(val, layout),
        "width" => {
            if let Some(rule) = parse_sizing_rule(val, em_base) {
                layout.width = rule;
            }
        }
        "height" => {
            if let Some(rule) = parse_sizing_rule(val, em_base) {
                layout.height = rule;
            }
        }
        "min-width" => layout.min_width = parse_optional_bound(val, em_base),
        "max-width" => layout.max_width = parse_optional_bound(val, em_base),
        "min-height" => layout.min_height = parse_optional_bound(val, em_base),
        "max-height" => layout.max_height = parse_optional_bound(val, em_base),
        "padding" => {
            if let Some(edges) = parse_box_edges(val, em_base) {
                layout.padding = edges;
            }
        }
        "padding-top" | "padding-block-start" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.padding.top = v;
            }
        }
        "padding-right" | "padding-inline-end" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.padding.right = v;
            }
        }
        "padding-bottom" | "padding-block-end" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.padding.bottom = v;
            }
        }
        "padding-left" | "padding-inline-start" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.padding.left = v;
            }
        }
        "padding-inline" => {
            let parts = split_top_level_whitespace(val);
            if let Some(start) = parts
                .first()
                .and_then(|p| parse_length_px(p, em_base, None))
            {
                let end = parts
                    .get(1)
                    .and_then(|p| parse_length_px(p, em_base, None))
                    .unwrap_or(start);
                layout.padding.left = start;
                layout.padding.right = end;
            }
        }
        "padding-block" => {
            let parts = split_top_level_whitespace(val);
            if let Some(start) = parts
                .first()
                .and_then(|p| parse_length_px(p, em_base, None))
            {
                let end = parts
                    .get(1)
                    .and_then(|p| parse_length_px(p, em_base, None))
                    .unwrap_or(start);
                layout.padding.top = start;
                layout.padding.bottom = end;
            }
        }
        "margin" => {
            if let Some(edges) = parse_box_edges(val, em_base) {
                layout.margin = edges;
            }
        }
        "margin-top" | "margin-block-start" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.margin.top = v;
            }
        }
        "margin-right" | "margin-inline-end" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.margin.right = v;
            }
        }
        "margin-bottom" | "margin-block-end" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.margin.bottom = v;
            }
        }
        "margin-left" | "margin-inline-start" => {
            if let Some(v) = parse_length_px(val, em_base, None) {
                layout.margin.left = v;
            }
        }
        "margin-inline" => {
            let parts = split_top_level_whitespace(val);
            if let Some(start) = parts
                .first()
                .and_then(|p| parse_length_px(p, em_base, None))
            {
                let end = parts
                    .get(1)
                    .and_then(|p| parse_length_px(p, em_base, None))
                    .unwrap_or(start);
                layout.margin.left = start;
                layout.margin.right = end;
            }
        }
        "margin-block" => {
            let parts = split_top_level_whitespace(val);
            if let Some(start) = parts
                .first()
                .and_then(|p| parse_length_px(p, em_base, None))
            {
                let end = parts
                    .get(1)
                    .and_then(|p| parse_length_px(p, em_base, None))
                    .unwrap_or(start);
                layout.margin.top = start;
                layout.margin.bottom = end;
            }
        }
        "gap" | "grid-gap" => {
            let parts = split_top_level_whitespace(val);
            if let Some(row) = parts.first().and_then(|p| parse_gap_scalar(p, em_base)) {
                let col = parts
                    .get(1)
                    .and_then(|p| parse_gap_scalar(p, em_base))
                    .unwrap_or(row);
                layout.gap_row = row;
                layout.gap_col = col;
            }
        }
        "row-gap" | "grid-row-gap" => {
            if let Some(v) = parse_gap_scalar(val, em_base) {
                layout.gap_row = v;
            }
        }
        "column-gap" | "grid-column-gap" => {
            if let Some(v) = parse_gap_scalar(val, em_base) {
                layout.gap_col = v;
            }
        }
        "position" => match val.to_ascii_lowercase().as_str() {
            "static" | "relative" => layout.position = PositionMode::Relative,
            "absolute" | "fixed" => layout.position = PositionMode::Absolute,
            _ => return true,
        },
        "inset" => {
            if let Some(edges) = parse_box_edges(val, em_base) {
                layout.inset_top = Some(edges.top);
                layout.inset_right = Some(edges.right);
                layout.inset_bottom = Some(edges.bottom);
                layout.inset_left = Some(edges.left);
            }
        }
        "top" => layout.inset_top = parse_optional_bound(val, em_base),
        "right" => layout.inset_right = parse_optional_bound(val, em_base),
        "bottom" => layout.inset_bottom = parse_optional_bound(val, em_base),
        "left" => layout.inset_left = parse_optional_bound(val, em_base),
        "grid-template-columns" => {
            if let Some(tracks) = parse_grid_tracks(val, em_base) {
                layout.grid_columns = tracks;
            }
        }
        "grid-template-rows" => {
            if let Some(tracks) = parse_grid_tracks(val, em_base) {
                layout.grid_rows = tracks;
            }
        }
        _ => return true,
    }
    false
}

fn first_radius(val: &str, em_base: f32) -> Option<f32> {
    let tok = split_top_level_whitespace(val).first().copied()?;
    parse_length_px(tok, em_base, Some(0.0)).map(|v| v.max(0.0))
}

fn parse_optional_bound(val: &str, em_base: f32) -> Option<f32> {
    let lower = val.trim().to_ascii_lowercase();
    if lower == "none" || lower == "auto" {
        None
    } else {
        parse_length_px(val, em_base, None)
    }
}

fn parse_gap_scalar(val: &str, em_base: f32) -> Option<f32> {
    if val.eq_ignore_ascii_case("normal") {
        Some(0.0)
    } else {
        parse_length_px(val, em_base, None).map(|v| v.max(0.0))
    }
}

fn parse_justify_content(val: &str) -> Option<JustifyContentKind> {
    match val.trim().to_ascii_lowercase().as_str() {
        "flex-start" | "start" | "left" => Some(JustifyContentKind::Start),
        "center" => Some(JustifyContentKind::Center),
        "flex-end" | "end" | "right" => Some(JustifyContentKind::End),
        "space-between" => Some(JustifyContentKind::SpaceBetween),
        "space-around" => Some(JustifyContentKind::SpaceAround),
        "space-evenly" => Some(JustifyContentKind::SpaceEvenly),
        _ => None,
    }
}

fn parse_align(val: &str) -> Option<AlignKind> {
    match val.trim().to_ascii_lowercase().as_str() {
        "stretch" => Some(AlignKind::Stretch),
        "flex-start" | "start" | "self-start" => Some(AlignKind::Start),
        "center" => Some(AlignKind::Center),
        "flex-end" | "end" | "self-end" => Some(AlignKind::End),
        "baseline" => Some(AlignKind::Baseline),
        _ => None,
    }
}

fn apply_flex_shorthand(val: &str, layout: &mut LayoutSpec) {
    let lower = val.trim().to_ascii_lowercase();
    match lower.as_str() {
        "none" => {
            layout.flex_grow = 0.0;
            layout.flex_shrink = 0.0;
        }
        "auto" => {
            layout.flex_grow = 1.0;
            layout.flex_shrink = 1.0;
        }
        _ => {
            let parts = split_top_level_whitespace(val);
            if let Some(grow) = parts.first().and_then(|p| p.parse::<f32>().ok()) {
                if grow.is_finite() {
                    layout.flex_grow = grow.max(0.0);
                }
            }
            if let Some(shrink) = parts.get(1).and_then(|p| p.parse::<f32>().ok()) {
                if shrink.is_finite() {
                    layout.flex_shrink = shrink.max(0.0);
                }
            }
        }
    }
}

/// Deterministic auditor flagging hardcoded color, radius, and spacing values not bound to tokens.
pub(crate) fn audit_scene_tokens(
    resolved_tokens: &BTreeMap<String, String>,
    theme_mode: ThemeMode,
    scene: &Scene,
) -> Vec<TokenAuditFinding> {
    let mut color_tokens: Vec<(String, u32)> = Vec::new();
    let mut length_tokens: Vec<(String, f32)> = Vec::new();

    for (name, raw_val) in resolved_tokens {
        if let Some(argb) = parse_color_argb(raw_val, theme_mode, None) {
            color_tokens.push((name.clone(), argb));
        } else if let Some(px) = parse_length_px(raw_val, DEFAULT_EM_PX, None) {
            length_tokens.push((name.clone(), px));
        }
    }

    let mut findings = Vec::new();

    for node_id in scene.iter_node_ids() {
        let Some(key) = scene.key_for_id(node_id) else {
            continue;
        };
        let Some(warm) = scene.warm.get(key) else {
            continue;
        };
        let style = &warm.resolved_style;
        let layout = &warm.layout;
        let bindings = &style.token_bindings;

        // Colors
        if let Some(fill) = style.fill_argb {
            if !has_any_binding(bindings, &["background-color", "fill", "background"]) {
                findings.push(TokenAuditFinding {
                    node_id,
                    property: "background-color".to_string(),
                    raw_value: format_argb_hex(fill),
                    suggested_token: closest_color_token(fill, &color_tokens),
                });
            }
        }
        if let Some(stroke) = style.stroke_argb {
            if !has_any_binding(bindings, &["border-color", "stroke", "border"]) {
                findings.push(TokenAuditFinding {
                    node_id,
                    property: "border-color".to_string(),
                    raw_value: format_argb_hex(stroke),
                    suggested_token: closest_color_token(stroke, &color_tokens),
                });
            }
        }
        if let Some(color) = style.color_argb {
            if !has_any_binding(bindings, &["color"]) {
                findings.push(TokenAuditFinding {
                    node_id,
                    property: "color".to_string(),
                    raw_value: format_argb_hex(color),
                    suggested_token: closest_color_token(color, &color_tokens),
                });
            }
        }

        // Corner radius
        if style.corner_radii.iter().any(|r| *r > 0.0)
            && !has_any_binding(
                bindings,
                &[
                    "border-radius",
                    "border-top-left-radius",
                    "border-top-right-radius",
                    "border-bottom-right-radius",
                    "border-bottom-left-radius",
                ],
            )
        {
            let first = style.corner_radii[0];
            let uniform = style.corner_radii.iter().all(|r| (*r - first).abs() < 1e-3);
            let raw_value = if uniform {
                format_px(first)
            } else {
                style
                    .corner_radii
                    .iter()
                    .map(|r| format_px(*r))
                    .collect::<Vec<_>>()
                    .join(" ")
            };
            let target_val = if uniform {
                first
            } else {
                style.corner_radii.iter().copied().sum::<f32>() / 4.0
            };
            findings.push(TokenAuditFinding {
                node_id,
                property: "border-radius".to_string(),
                raw_value,
                suggested_token: closest_length_token(
                    target_val,
                    &length_tokens,
                    &["radius", "radii", "corner", "round"],
                ),
            });
        }

        // Padding edges
        let p = layout.padding;
        let padding_checks = [
            (
                "padding-top",
                p.top,
                &[
                    "padding",
                    "padding-block",
                    "padding-block-start",
                    "padding-top",
                ][..],
            ),
            (
                "padding-right",
                p.right,
                &[
                    "padding",
                    "padding-inline",
                    "padding-inline-end",
                    "padding-right",
                ][..],
            ),
            (
                "padding-bottom",
                p.bottom,
                &[
                    "padding",
                    "padding-block",
                    "padding-block-end",
                    "padding-bottom",
                ][..],
            ),
            (
                "padding-left",
                p.left,
                &[
                    "padding",
                    "padding-inline",
                    "padding-inline-start",
                    "padding-left",
                ][..],
            ),
        ];
        let any_padding_bound = has_any_binding(
            bindings,
            &[
                "padding",
                "padding-inline",
                "padding-block",
                "padding-top",
                "padding-right",
                "padding-bottom",
                "padding-left",
                "padding-inline-start",
                "padding-inline-end",
                "padding-block-start",
                "padding-block-end",
            ],
        );
        if !any_padding_bound
            && p.top > 0.0
            && (p.top - p.right).abs() < 1e-3
            && (p.top - p.bottom).abs() < 1e-3
            && (p.top - p.left).abs() < 1e-3
        {
            findings.push(TokenAuditFinding {
                node_id,
                property: "padding".to_string(),
                raw_value: format_px(p.top),
                suggested_token: closest_length_token(
                    p.top,
                    &length_tokens,
                    &["space", "spacing", "pad", "gap"],
                ),
            });
        } else {
            for (prop_name, val, bound_keys) in padding_checks {
                if val > 0.0 && !has_any_binding(bindings, bound_keys) {
                    findings.push(TokenAuditFinding {
                        node_id,
                        property: prop_name.to_string(),
                        raw_value: format_px(val),
                        suggested_token: closest_length_token(
                            val,
                            &length_tokens,
                            &["space", "spacing", "pad", "gap"],
                        ),
                    });
                }
            }
        }

        // Gaps
        let gap_bound_both = has_any_binding(bindings, &["gap", "grid-gap"]);
        if !gap_bound_both
            && layout.gap_row > 0.0
            && (layout.gap_row - layout.gap_col).abs() < 1e-3
            && !has_any_binding(
                bindings,
                &["row-gap", "column-gap", "grid-row-gap", "grid-column-gap"],
            )
        {
            findings.push(TokenAuditFinding {
                node_id,
                property: "gap".to_string(),
                raw_value: format_px(layout.gap_row),
                suggested_token: closest_length_token(
                    layout.gap_row,
                    &length_tokens,
                    &["gap", "space", "spacing"],
                ),
            });
        } else {
            if layout.gap_row > 0.0
                && !has_any_binding(bindings, &["gap", "grid-gap", "row-gap", "grid-row-gap"])
            {
                findings.push(TokenAuditFinding {
                    node_id,
                    property: "row-gap".to_string(),
                    raw_value: format_px(layout.gap_row),
                    suggested_token: closest_length_token(
                        layout.gap_row,
                        &length_tokens,
                        &["gap", "space", "spacing"],
                    ),
                });
            }
            if layout.gap_col > 0.0
                && !has_any_binding(
                    bindings,
                    &["gap", "grid-gap", "column-gap", "grid-column-gap"],
                )
            {
                findings.push(TokenAuditFinding {
                    node_id,
                    property: "column-gap".to_string(),
                    raw_value: format_px(layout.gap_col),
                    suggested_token: closest_length_token(
                        layout.gap_col,
                        &length_tokens,
                        &["gap", "space", "spacing"],
                    ),
                });
            }
        }
    }

    findings.sort_by(|a, b| (a.node_id, &a.property).cmp(&(b.node_id, &b.property)));
    findings
}

fn has_any_binding(bindings: &BTreeMap<String, String>, keys: &[&str]) -> bool {
    keys.iter().any(|k| bindings.contains_key(*k))
}

fn closest_color_token(target_argb: u32, candidates: &[(String, u32)]) -> Option<String> {
    let [ta, tr, tg, tb] = target_argb.to_be_bytes();
    candidates
        .iter()
        .min_by(|(name_a, ca), (name_b, cb)| {
            let da = color_dist_sq((ta, tr, tg, tb), *ca);
            let db = color_dist_sq((ta, tr, tg, tb), *cb);
            da.cmp(&db).then_with(|| name_a.cmp(name_b))
        })
        .map(|(name, _)| name.clone())
}

fn color_dist_sq(target: (u8, u8, u8, u8), cand: u32) -> u32 {
    let [ca, cr, cg, cb] = cand.to_be_bytes();
    let da = target.0.abs_diff(ca) as u32;
    let dr = target.1.abs_diff(cr) as u32;
    let dg = target.2.abs_diff(cg) as u32;
    let db = target.3.abs_diff(cb) as u32;
    da * da + dr * dr + dg * dg + db * db
}

fn closest_length_token(
    target_px: f32,
    candidates: &[(String, f32)],
    preferred_keywords: &[&str],
) -> Option<String> {
    let preferred: Vec<&(String, f32)> = candidates
        .iter()
        .filter(|(name, _)| {
            let lower = name.to_ascii_lowercase();
            preferred_keywords.iter().any(|kw| lower.contains(kw))
        })
        .collect();

    let pool: Box<dyn Iterator<Item = &(String, f32)>> = if !preferred.is_empty() {
        Box::new(preferred.into_iter())
    } else {
        Box::new(candidates.iter())
    };

    pool.min_by(|(name_a, va), (name_b, vb)| {
        let da = (target_px - *va).abs();
        let db = (target_px - *vb).abs();
        da.total_cmp(&db).then_with(|| name_a.cmp(name_b))
    })
    .map(|(name, _)| name.clone())
}
