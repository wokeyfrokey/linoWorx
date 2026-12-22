#![forbid(unsafe_code)]

//! Pure headless CSS styling engine for Worx Suite / LinoWorx.
//!
//! Wraps `lightningcss` completely inside this crate (zero AST types leak publicly),
//! resolves `:root` design tokens with Light/Dark theme modes, cascades class rules
//! plus `WarmNode.inline_style` overrides onto `worx_core::Scene`, emits UTF-16
//! start diagnostics while preserving last valid state on syntax errors, and
//! provides deterministic blast-radius and hardcoded-token audit queries.

mod apply;
mod parser;
mod values;

use crate::apply::{apply_styles_to_scene, audit_scene_tokens, inspect_rule_diagnostics};
use crate::parser::{parse_stylesheet, ParsedRule};
use crate::values::{expand_vars, extract_var_refs, normalize_token_name};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use worx_core::{NodeId, Scene};

/// Active semantic token theme mode.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum ThemeMode {
    #[default]
    Light,
    Dark,
}

/// Severity level for CSS diagnostics reported to code editors.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DiagnosticSeverity {
    Error,
    Warning,
}

/// CSS diagnostic using `lightningcss` start coordinates (`line` 0-indexed, `column` 1-indexed in UTF-16 code units).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct CssDiagnostic {
    pub line: u32,
    pub column: u32,
    pub message: String,
    pub severity: DiagnosticSeverity,
}

/// Finding emitted by [`StyleEngine::audit_hardcoded_tokens`] for unbound values.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct TokenAuditFinding {
    pub node_id: NodeId,
    pub property: String,
    pub raw_value: String,
    pub suggested_token: Option<String>,
}

/// Result of attempting to apply a CSS stylesheet onto a [`Scene`].
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct StyleApplyOutcome {
    pub accepted: bool,
    pub diagnostics: Vec<CssDiagnostic>,
}

/// Stateful stylesheet parser, token store, cascade resolver, and deterministic token auditor.
#[derive(Clone, Debug, Default)]
pub struct StyleEngine {
    theme_mode: ThemeMode,
    base_tokens: BTreeMap<String, String>,
    light_tokens: BTreeMap<String, String>,
    dark_tokens: BTreeMap<String, String>,
    /// Raw token table merged for the active `theme_mode` (prior to `var()` expansion).
    merged_raw_tokens: BTreeMap<String, String>,
    /// Resolved token values for the active `theme_mode` (after recursive `var()` expansion).
    resolved_tokens: BTreeMap<String, String>,
    /// Direct `var()` references inside each token for transitive blast-radius lookup.
    token_refs: BTreeMap<String, Vec<String>>,
    /// Last valid parsed stylesheet rules.
    rules: Vec<ParsedRule>,
    /// Nodes last mutated by this engine (so removed rules clear stale styles cleanly).
    styled_nodes: BTreeSet<NodeId>,
}

impl StyleEngine {
    pub fn new() -> Self {
        Self::default()
    }

    /// Switches the active theme mode and immediately re-resolves semantic tokens.
    ///
    /// Call [`StyleEngine::apply_css_sheet`] afterward to push updated theme styles onto a `Scene`.
    pub fn set_theme_mode(&mut self, mode: ThemeMode) {
        if self.theme_mode != mode {
            self.theme_mode = mode;
            self.rebuild_token_tables();
        }
    }

    pub fn theme_mode(&self) -> ThemeMode {
        self.theme_mode
    }

    /// Returns the resolved `:root` custom properties for the active [`ThemeMode`].
    pub fn tokens(&self) -> BTreeMap<String, String> {
        self.resolved_tokens.clone()
    }

    /// Parses `css` with `lightningcss` (`error_recovery: true`), resolves tokens and cascade
    /// rules, and writes resulting styles/layout onto `scene`.
    ///
    /// If any [`DiagnosticSeverity::Error`] is reported, the previous valid token store,
    /// node styles, and `scene.css_sheet` are preserved untouched and `accepted` is `false`.
    /// When `accepted` is `true`, `scene.css_sheet` is updated directly without pushing
    /// undo history (leaving history management to the caller).
    pub fn apply_css_sheet(&mut self, css: &str, scene: &mut Scene) -> StyleApplyOutcome {
        let mut parsed = parse_stylesheet(css);
        let candidate_merged = merge_raw_tokens(
            &parsed.base_tokens,
            &parsed.light_tokens,
            &parsed.dark_tokens,
            self.theme_mode,
        );
        let (candidate_resolved, candidate_refs) = resolve_token_map(&candidate_merged);

        inspect_rule_diagnostics(
            &parsed.rules,
            self.theme_mode,
            &candidate_resolved,
            &mut parsed.diagnostics,
        );

        let has_errors = parsed
            .diagnostics
            .iter()
            .any(|d| d.severity == DiagnosticSeverity::Error);

        if has_errors {
            return StyleApplyOutcome {
                accepted: false,
                diagnostics: parsed.diagnostics,
            };
        }

        // Commit parsed state only after error-free validation.
        self.base_tokens = parsed.base_tokens;
        self.light_tokens = parsed.light_tokens;
        self.dark_tokens = parsed.dark_tokens;
        self.merged_raw_tokens = candidate_merged;
        self.resolved_tokens = candidate_resolved;
        self.token_refs = candidate_refs;
        self.rules = parsed.rules;

        let (newly_styled, inline_warnings) = apply_styles_to_scene(
            &self.rules,
            self.theme_mode,
            &self.resolved_tokens,
            &self.styled_nodes,
            scene,
        );
        self.styled_nodes = newly_styled;
        parsed.diagnostics.extend(inline_warnings);

        // Update sheet text directly so the caller decides undo/history batching.
        scene.css_sheet = css.to_string();

        StyleApplyOutcome {
            accepted: true,
            diagnostics: parsed.diagnostics,
        }
    }

    /// Returns sorted [`NodeId`]s referencing `token_name` directly or via semantic token aliases.
    ///
    /// `token_name` is normalized with or without a leading `--`.
    pub fn nodes_using_token(&self, token_name: &str, scene: &Scene) -> Vec<NodeId> {
        let target = normalize_token_name(token_name);
        let impacted = self.collect_impacted_tokens(&target);

        let mut matches = Vec::new();
        for node_id in scene.iter_node_ids() {
            let Some(key) = scene.key_for_id(node_id) else {
                continue;
            };
            let Some(warm) = scene.warm.get(key) else {
                continue;
            };
            let uses_token = warm
                .resolved_style
                .token_bindings
                .values()
                .any(|bound| impacted.contains(&normalize_token_name(bound)));
            if uses_token {
                matches.push(node_id);
            }
        }
        matches.sort_unstable();
        matches
    }

    /// Deterministically flags hardcoded color, corner-radius, and spacing values not bound
    /// to a `--token`, suggesting the closest matching token from the active theme.
    pub fn audit_hardcoded_tokens(&self, scene: &Scene) -> Vec<TokenAuditFinding> {
        audit_scene_tokens(&self.resolved_tokens, self.theme_mode, scene)
    }

    fn rebuild_token_tables(&mut self) {
        self.merged_raw_tokens = merge_raw_tokens(
            &self.base_tokens,
            &self.light_tokens,
            &self.dark_tokens,
            self.theme_mode,
        );
        let (resolved, refs) = resolve_token_map(&self.merged_raw_tokens);
        self.resolved_tokens = resolved;
        self.token_refs = refs;
    }

    fn collect_impacted_tokens(&self, target: &str) -> BTreeSet<String> {
        let mut impacted = BTreeSet::new();
        impacted.insert(target.to_string());

        // Fixed-point reverse reachability across token alias chains with cycle safety.
        loop {
            let mut added = false;
            for (tok, refs) in &self.token_refs {
                if !impacted.contains(tok) && refs.iter().any(|r| impacted.contains(r)) {
                    impacted.insert(tok.clone());
                    added = true;
                }
            }
            if !added {
                break;
            }
        }
        impacted
    }
}

fn merge_raw_tokens(
    base: &BTreeMap<String, String>,
    light: &BTreeMap<String, String>,
    dark: &BTreeMap<String, String>,
    mode: ThemeMode,
) -> BTreeMap<String, String> {
    let mut merged = base.clone();
    let overrides = match mode {
        ThemeMode::Light => light,
        ThemeMode::Dark => dark,
    };
    for (k, v) in overrides {
        merged.insert(k.clone(), v.clone());
    }
    merged
}

fn resolve_token_map(
    raw: &BTreeMap<String, String>,
) -> (BTreeMap<String, String>, BTreeMap<String, Vec<String>>) {
    let mut resolved = BTreeMap::new();
    let mut refs = BTreeMap::new();
    for (name, raw_val) in raw {
        refs.insert(name.clone(), extract_var_refs(raw_val));
        let exp = expand_vars(raw_val, raw);
        resolved.insert(name.clone(), exp.value.trim().to_string());
    }
    (resolved, refs)
}

#[cfg(test)]
mod tests {
    use super::*;
    use worx_core::{
        DirtyFlags, DisplayMode, Edges, FlexDirectionKind, GridTrack, JustifyContentKind,
        LayerEffect, NodeKind, PositionMode, Rect, ShapeKind, SizingRule,
    };

    fn make_rect_node(scene: &mut Scene, name: &str, css_class: Option<&str>) -> NodeId {
        let id = scene
            .create_node(
                name,
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [0.0; 4],
                }),
                None,
                Rect::new(0.0, 0.0, 120.0, 48.0),
                100,
            )
            .expect("create node");
        if let Some(cls) = css_class {
            scene
                .set_css_class(id, Some(cls.to_string()), 101)
                .expect("set class");
        }
        id
    }

    #[test]
    fn valid_parse_tokens_cascade_inline_override_and_layout_mapping() {
        let mut scene = Scene::new();
        let card = make_rect_node(&mut scene, "Card", Some("card-primary"));
        let key = scene.key_for_id(card).expect("key");
        scene.warm[key]
            .inline_style
            .insert("background-color".to_string(), "#FF00AA".to_string());
        scene.clear_dirty_flags(DirtyFlags::ALL);

        let css = r#"
            :root {
                --brand-blue: #0A84FF;
                --accent: var(--brand-blue);
                --radius-md: 12px;
                --space-md: 16px;
            }
            .card-base, .card-primary {
                background-color: var(--accent);
                border-color: #222222;
                border-width: 2px;
                border-radius: var(--radius-md);
                opacity: 0.9;
                display: flex;
                flex-direction: column;
                justify-content: space-between;
                padding: var(--space-md);
                gap: 8px;
                width: 320px;
                height: auto;
                position: absolute;
                top: 10px;
                left: 20px;
                grid-template-columns: 120px 1fr 25% auto;
                font-family: "Inter";
                font-size: 18px;
                font-weight: 600;
                line-height: 1.5;
                box-shadow: 0 4px 12px rgba(0, 0, 0, 0.25), inset 0 1px 2px #FFFFFF;
                filter: blur(6px);
            }
        "#;

        let mut engine = StyleEngine::new();
        let outcome = engine.apply_css_sheet(css, &mut scene);
        assert!(outcome.accepted, "diagnostics: {:?}", outcome.diagnostics);
        assert!(outcome.diagnostics.is_empty());
        assert_eq!(scene.css_sheet, css);
        assert_eq!(
            engine.tokens().get("--accent").map(String::as_str),
            Some("#0a84ff")
        );

        let warm = &scene.warm[key];
        assert_eq!(warm.resolved_style.fill_argb, Some(0xFFFF_00AA));
        assert_eq!(warm.resolved_style.stroke_argb, Some(0xFF22_2222));
        assert_eq!(warm.resolved_style.stroke_width, 2.0);
        assert_eq!(warm.resolved_style.corner_radii, [12.0; 4]);
        assert!((warm.resolved_style.opacity - 0.9).abs() < 1e-4);
        assert!((scene.hot[key].opacity - 0.9).abs() < 1e-4);
        assert_eq!(warm.resolved_style.font_family.as_deref(), Some("Inter"));
        assert_eq!(warm.resolved_style.font_size, Some(18.0));
        assert_eq!(warm.resolved_style.font_weight, Some(600));
        assert_eq!(warm.resolved_style.line_height, Some(1.5));
        assert_eq!(
            warm.resolved_style.inline_overrides,
            vec!["background-color".to_string()]
        );
        assert_eq!(
            warm.resolved_style
                .token_bindings
                .get("border-radius")
                .map(String::as_str),
            Some("--radius-md")
        );
        assert_eq!(
            warm.resolved_style.effects.len(),
            3,
            "expected drop shadow, inner shadow, and blur"
        );
        assert!(matches!(
            warm.resolved_style.effects[0],
            LayerEffect::DropShadow {
                dx: 0.0,
                dy: 4.0,
                blur: 12.0,
                ..
            }
        ));
        assert!(matches!(
            warm.resolved_style.effects[1],
            LayerEffect::InnerShadow {
                dx: 0.0,
                dy: 1.0,
                blur: 2.0,
                ..
            }
        ));
        assert!(matches!(
            warm.resolved_style.effects[2],
            LayerEffect::GaussianBlur { radius: 6.0 }
        ));

        let layout = &warm.layout;
        assert_eq!(layout.display, DisplayMode::Flex);
        assert_eq!(layout.flex_direction, FlexDirectionKind::Column);
        assert_eq!(layout.justify_content, JustifyContentKind::SpaceBetween);
        assert_eq!(layout.padding, Edges::all(16.0));
        assert_eq!(layout.gap_row, 8.0);
        assert_eq!(layout.gap_col, 8.0);
        assert_eq!(layout.width, SizingRule::Fixed { value: 320.0 });
        assert_eq!(layout.height, SizingRule::Hug);
        assert_eq!(layout.position, PositionMode::Absolute);
        assert_eq!(layout.inset_top, Some(10.0));
        assert_eq!(layout.inset_left, Some(20.0));
        assert_eq!(
            layout.grid_columns,
            vec![
                GridTrack::Px { value: 120.0 },
                GridTrack::Fr { value: 1.0 },
                GridTrack::Percent { value: 25.0 },
                GridTrack::Auto,
            ]
        );
        assert!(scene.hot[key].dirty.contains(
            DirtyFlags::STYLE
                .union(DirtyFlags::LAYOUT)
                .union(DirtyFlags::PAINT)
        ));
    }

    #[test]
    fn modern_css_values_oklch_color_mix_display_p3_calc_clamp_logical_padding() {
        let mut scene = Scene::new();
        let node = make_rect_node(&mut scene, "Modern", Some("modern"));
        let key = scene.key_for_id(node).expect("key");

        let css = r#"
            .modern {
                background-color: oklch(0.65 0.2 250 / 0.8);
                border-color: color-mix(in srgb, #FF0000 50%, #0000FF);
                color: color(display-p3 1 0 0);
                width: clamp(200px, calc(10rem + 80px), 320px);
                height: calc(40dp + 8px);
                padding-inline: 12px 24px;
                padding-block: 10px;
                border-radius: 8px 16px;
            }
        "#;

        let mut engine = StyleEngine::new();
        let outcome = engine.apply_css_sheet(css, &mut scene);
        assert!(outcome.accepted, "diagnostics: {:?}", outcome.diagnostics);

        let style = &scene.warm[key].resolved_style;
        let fill = style.fill_argb.expect("oklch fill");
        let [fa, _, _, fb] = fill.to_be_bytes();
        assert!(
            (fa as i32 - 204).abs() <= 2,
            "expected ~0.8 alpha, got {fa}"
        );
        assert!(fb > 150, "hue 250 should lean blue, got {fill:#08X}");

        let stroke = style.stroke_argb.expect("color-mix stroke");
        let [sa, sr, sg, sb] = stroke.to_be_bytes();
        assert_eq!(sa, 255);
        assert!((sr as i32 - 128).abs() <= 2 && sg <= 2 && (sb as i32 - 128).abs() <= 2);

        let text_color = style.color_argb.expect("display-p3 color");
        let [_, tr, _, _] = text_color.to_be_bytes();
        assert!(
            tr >= 250,
            "display-p3 pure red should clamp red high, got {text_color:#08X}"
        );

        let layout = &scene.warm[key].layout;
        // 10rem (160) + 80 = 240, clamped in [200, 320]
        assert_eq!(layout.width, SizingRule::Fixed { value: 240.0 });
        assert_eq!(layout.height, SizingRule::Fixed { value: 48.0 });
        assert_eq!(
            layout.padding,
            Edges {
                top: 10.0,
                right: 24.0,
                bottom: 10.0,
                left: 12.0,
            }
        );
        assert_eq!(style.corner_radii, [8.0, 16.0, 8.0, 16.0]);
    }

    #[test]
    fn broken_css_preserves_last_valid_state_and_reports_utf16_diagnostics() {
        let mut scene = Scene::new();
        let node = make_rect_node(&mut scene, "Panel", Some("panel"));
        let key = scene.key_for_id(node).expect("key");

        let valid_css = ":root { --bg: #112233; }\n.panel { background-color: var(--bg); }";
        let mut engine = StyleEngine::new();
        let ok = engine.apply_css_sheet(valid_css, &mut scene);
        assert!(ok.accepted);
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF11_2233));

        // Line 1 (0-indexed) has syntax error with an emoji prefix before the broken brace
        // to confirm UTF-16 column accounting.
        let broken_css = ":root { --bg: #FFFFFF; }\n/* 😀 */ .panel { background-color: #AABBCC;";
        let bad = engine.apply_css_sheet(broken_css, &mut scene);
        assert!(!bad.accepted);
        assert!(bad
            .diagnostics
            .iter()
            .any(|d| d.severity == DiagnosticSeverity::Error));
        let err_diag = bad
            .diagnostics
            .iter()
            .find(|d| d.severity == DiagnosticSeverity::Error)
            .expect("error diagnostic");
        assert_eq!(err_diag.line, 1);
        assert!(err_diag.column >= 1, "column is 1-indexed");
        // Verify unclosed brace after `/* 😀 */ .panel ` counts 😀 as 2 UTF-16 code units:
        // "/* " (3) + "😀" (2) + " */ .panel " (11) + "{" (1-indexed = 17).
        assert_eq!(err_diag.column, 17);

        // Prior valid state on both engine and scene must remain untouched.
        // lightningcss normalizes `#112233` to canonical shorthand `#123` when printing tokens.
        assert_eq!(
            engine.tokens().get("--bg").map(String::as_str),
            Some("#123")
        );
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF11_2233));
        assert_eq!(scene.css_sheet, valid_css);

        // Also verify lightningcss error_recovery syntax error (missing colon) and
        // incomplete value (`padding: 1`) reject cleanly without overwriting valid state.
        let missing_colon = ":root { --bg: #000000; }\n.panel { background-color #AABBCC; }";
        let mc_out = engine.apply_css_sheet(missing_colon, &mut scene);
        assert!(!mc_out.accepted);
        assert!(mc_out
            .diagnostics
            .iter()
            .any(|d| d.severity == DiagnosticSeverity::Error && d.line == 1));
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF11_2233));

        // Note: lightningcss 1.0.0-alpha.72 accepts unitless non-zero lengths as px (quirks mode),
        // so test invalid value syntax (`padding: abc;`) and empty value (`padding: ;`).
        let invalid_padding = ":root { --bg: #000000; }\n.panel { padding: abc; }";
        let pp_out = engine.apply_css_sheet(invalid_padding, &mut scene);
        assert!(!pp_out.accepted);
        assert!(pp_out
            .diagnostics
            .iter()
            .any(|d| d.severity == DiagnosticSeverity::Error && d.line == 1));
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF11_2233));
        assert_eq!(scene.css_sheet, valid_css);

        let empty_padding = ":root { --bg: #000000; }\n.panel { padding: ; }";
        let ep_out = engine.apply_css_sheet(empty_padding, &mut scene);
        assert!(!ep_out.accepted);
        assert!(ep_out
            .diagnostics
            .iter()
            .any(|d| d.severity == DiagnosticSeverity::Error && d.line == 1));
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF11_2233));
        assert_eq!(scene.css_sheet, valid_css);
    }

    #[test]
    fn nodes_using_token_finds_direct_and_transitive_references() {
        let mut scene = Scene::new();
        let a = make_rect_node(&mut scene, "A", Some("accent-btn"));
        let b = make_rect_node(&mut scene, "B", Some("accent-outline"));
        let c = make_rect_node(&mut scene, "C", Some("plain"));

        let css = r#"
            :root {
                --blue-500: #0A84FF;
                --color-accent: var(--blue-500);
                --neutral: #666666;
            }
            .accent-btn { background-color: var(--color-accent); }
            .accent-outline { border-color: var(--blue-500); }
            .plain { background-color: var(--neutral); }
        "#;
        let mut engine = StyleEngine::new();
        let out = engine.apply_css_sheet(css, &mut scene);
        assert!(out.accepted);

        assert_eq!(engine.nodes_using_token("--color-accent", &scene), vec![a]);
        assert_eq!(engine.nodes_using_token("color-accent", &scene), vec![a]);
        assert_eq!(engine.nodes_using_token("--blue-500", &scene), vec![a, b]);
        assert_eq!(engine.nodes_using_token("neutral", &scene), vec![c]);
        assert!(engine.nodes_using_token("--unused", &scene).is_empty());
    }

    #[test]
    fn theme_mode_swap_resolves_light_and_dark_tokens() {
        let mut scene = Scene::new();
        let card = make_rect_node(&mut scene, "Card", Some("surface"));
        let key = scene.key_for_id(card).expect("key");

        let css = r#"
            :root {
                --surface: #F5F5F7;
                --ink: #111111;
            }
            :root[data-theme="dark"] {
                --surface: #1C1C1E;
            }
            @media (prefers-color-scheme: dark) {
                :root {
                    --ink: #FAFAFA;
                }
            }
            .surface {
                background-color: var(--surface);
                color: var(--ink);
            }
        "#;

        let mut engine = StyleEngine::new();
        assert_eq!(engine.theme_mode(), ThemeMode::Light);
        let light_out = engine.apply_css_sheet(css, &mut scene);
        assert!(light_out.accepted);
        assert_eq!(
            engine.tokens().get("--surface").map(String::as_str),
            Some("#f5f5f7")
        );
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFFF5_F5F7));
        assert_eq!(scene.warm[key].resolved_style.color_argb, Some(0xFF11_1111));

        // Switching mode updates tokens immediately.
        engine.set_theme_mode(ThemeMode::Dark);
        assert_eq!(
            engine.tokens().get("--surface").map(String::as_str),
            Some("#1c1c1e")
        );
        assert_eq!(
            engine.tokens().get("--ink").map(String::as_str),
            Some("#fafafa")
        );

        // Re-applying updates the Scene node styles.
        let dark_out = engine.apply_css_sheet(css, &mut scene);
        assert!(dark_out.accepted);
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF1C_1C1E));
        assert_eq!(scene.warm[key].resolved_style.color_argb, Some(0xFFFA_FAFA));
    }

    #[test]
    fn unpreviewed_property_emits_warning_and_stays_accepted() {
        let mut scene = Scene::new();
        let glass = make_rect_node(&mut scene, "Glass", Some("glass"));
        let key = scene.key_for_id(glass).expect("key");

        let css = r#"
            .glass {
                background-color: #FFFFFF;
                backdrop-filter: blur(12px);
                cursor: pointer;
                transition: opacity 200ms ease;
                user-select: none;
                box-decoration-break: clone;
            }
        "#;
        let mut engine = StyleEngine::new();
        let out = engine.apply_css_sheet(css, &mut scene);
        assert!(
            out.accepted,
            "warnings must not reject sheet: {:?}",
            out.diagnostics
        );
        assert!(out
            .diagnostics
            .iter()
            .all(|d| d.severity == DiagnosticSeverity::Warning));
        assert_eq!(out.diagnostics.len(), 5);
        assert!(out
            .diagnostics
            .iter()
            .all(|d| d.message.contains("Preserved for OpenCode export")));

        let unpreviewed = &scene.warm[key].resolved_style.unpreviewed_properties;
        assert!(unpreviewed.contains_key("backdrop-filter"));
        assert!(unpreviewed.contains_key("cursor"));
        assert!(unpreviewed.contains_key("transition"));
        assert!(unpreviewed.contains_key("user-select"));
        assert!(unpreviewed.contains_key("box-decoration-break"));
    }

    #[test]
    fn audit_hardcoded_tokens_is_deterministic_and_suggests_closest_token() {
        let mut scene = Scene::new();
        let card = make_rect_node(&mut scene, "DraftCard", Some("draft"));
        let clean = make_rect_node(&mut scene, "CleanCard", Some("clean"));
        let _ = clean;

        let css = r#"
            :root {
                --color-accent: #0A84FF;
                --color-surface: #FFFFFF;
                --radius-md: 12px;
                --space-md: 16px;
            }
            .draft {
                background-color: #0B85FE;
                border-radius: 11px;
                padding: 15px;
                gap: 17px;
            }
            .clean {
                background-color: var(--color-accent);
                border-radius: var(--radius-md);
                padding: var(--space-md);
                gap: var(--space-md);
            }
        "#;
        let mut engine = StyleEngine::new();
        let out = engine.apply_css_sheet(css, &mut scene);
        assert!(out.accepted);

        let findings = engine.audit_hardcoded_tokens(&scene);
        assert_eq!(findings.len(), 4);
        assert!(findings.iter().all(|f| f.node_id == card));
        assert_eq!(findings[0].property, "background-color");
        assert_eq!(findings[0].raw_value, "#0B85FE");
        assert_eq!(
            findings[0].suggested_token.as_deref(),
            Some("--color-accent")
        );

        assert_eq!(findings[1].property, "border-radius");
        assert_eq!(findings[1].raw_value, "11px");
        assert_eq!(findings[1].suggested_token.as_deref(), Some("--radius-md"));

        assert_eq!(findings[2].property, "gap");
        assert_eq!(findings[2].raw_value, "17px");
        assert_eq!(findings[2].suggested_token.as_deref(), Some("--space-md"));

        assert_eq!(findings[3].property, "padding");
        assert_eq!(findings[3].raw_value, "15px");
        assert_eq!(findings[3].suggested_token.as_deref(), Some("--space-md"));

        // Verify exact determinism across repeated runs.
        assert_eq!(findings, engine.audit_hardcoded_tokens(&scene));
    }
}
