use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write;

use serde::{Deserialize, Serialize};
use serde_json::{Number, Value};
use worx_core::{EngineError, EngineResult};

use crate::svg_io::{escape_xml, fmt_f32};

const CANONICAL_SIZE: f32 = 24.0;
const CANONICAL_VIEWBOX: [f32; 4] = [0.0, 0.0, 24.0, 24.0];

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum IconKind {
    Glyph,
    Logo,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct IngestedIcon {
    pub id: String,
    pub name: String,
    pub kind: IconKind,
    pub tintable: bool,
    pub viewbox: [f32; 4],
    pub tags: Vec<String>,
    pub svg_path: String,
    pub svg_content: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct IconPackManifest {
    pub schema_version: u32,
    pub pack_id: String,
    pub display_name: String,
    pub source_type: String,
    pub icons: Vec<IngestedIcon>,
}

/// Ingests either a single SVG icon/logo or an SVG `<symbol>` sprite sheet into a normalized
/// `IconPackManifest`.
///
/// - Detects `<symbol id="..." viewBox="...">` sprite sheets and splits each symbol into its own icon.
/// - Classifies monochrome / `currentColor` assets as `IconKind::Glyph` (`tintable = true`,
///   normalizing concrete strokes/fills to `currentColor`) vs multi-color assets as `IconKind::Logo`
///   (`tintable = false`, preserving brand colors).
/// - Normalizes any source `viewBox` (e.g. `0 0 256 256`) to `[0.0, 0.0, 24.0, 24.0]` with a
///   centered aspect-fit scaling transform.
pub fn ingest_svg_asset(
    svg_text: &str,
    pack_id: &str,
    default_name: &str,
) -> EngineResult<IconPackManifest> {
    if svg_text.trim().is_empty() {
        return Err(EngineError::SvgError {
            message: "SVG asset input is empty".to_string(),
        });
    }

    let doc = usvg::roxmltree::Document::parse(svg_text).map_err(|e| EngineError::SvgError {
        message: format!("Invalid SVG XML: {e}"),
    })?;
    let root = doc.root_element();
    if root.tag_name().name() != "svg" {
        return Err(EngineError::SvgError {
            message: format!(
                "Expected root <svg> element, found <{}>",
                root.tag_name().name()
            ),
        });
    }

    let pack_slug = sanitize_slug(pack_id, '_', "custom_pack");
    let display_name = if default_name.trim().is_empty() {
        pack_slug.clone()
    } else {
        default_name.trim().to_string()
    };
    let root_vb = extract_viewbox(root).unwrap_or(CANONICAL_VIEWBOX);

    let symbols: Vec<usvg::roxmltree::Node<'_, '_>> = root
        .descendants()
        .filter(|n| n.is_element() && n.tag_name().name() == "symbol")
        .collect();

    let (source_type, mut icons) = if !symbols.is_empty() {
        let mut parsed = Vec::with_capacity(symbols.len());
        for (idx, sym) in symbols.into_iter().enumerate() {
            let raw_id = sym
                .attribute("id")
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned)
                .unwrap_or_else(|| format!("icon-{}", idx + 1));
            let sym_vb = extract_viewbox(sym).unwrap_or(root_vb);
            let icon = process_single_icon(&pack_slug, &raw_id, sym, sym_vb)?;
            parsed.push(icon);
        }
        ("symbol_sprite".to_string(), parsed)
    } else {
        // Validate single SVG through usvg before normalizing.
        usvg::Tree::from_str(svg_text, &usvg::Options::default()).map_err(|e| {
            EngineError::SvgError {
                message: e.to_string(),
            }
        })?;
        let raw_name = if default_name.trim().is_empty() {
            "icon"
        } else {
            default_name.trim()
        };
        let icon = process_single_icon(&pack_slug, raw_name, root, root_vb)?;
        ("single_svg".to_string(), vec![icon])
    };

    icons.sort_by(|a, b| a.id.cmp(&b.id));

    Ok(IconPackManifest {
        schema_version: 1,
        pack_id: pack_slug,
        display_name,
        source_type,
        icons,
    })
}

/// Serializes `manifest` to deterministic `BTreeMap`-sorted JSON matching the `icon_manifest.json`
/// schema (`id`, `kind`, `name`, `svg_path`, `tags`, `tintable`, `viewbox`).
pub fn serialize_manifest_json(manifest: &IconPackManifest) -> EngineResult<String> {
    let mut sorted_icons = manifest.icons.clone();
    sorted_icons.sort_by(|a, b| a.id.cmp(&b.id));

    let icons_val: Vec<Value> = sorted_icons
        .into_iter()
        .map(|icon| {
            let mut obj = BTreeMap::new();
            obj.insert("id".to_string(), Value::String(icon.id));
            obj.insert(
                "kind".to_string(),
                Value::String(
                    match icon.kind {
                        IconKind::Glyph => "glyph",
                        IconKind::Logo => "logo",
                    }
                    .to_string(),
                ),
            );
            obj.insert("name".to_string(), Value::String(icon.name));
            obj.insert("svg_path".to_string(), Value::String(icon.svg_path));
            obj.insert(
                "tags".to_string(),
                Value::Array(icon.tags.into_iter().map(Value::String).collect()),
            );
            obj.insert("tintable".to_string(), Value::Bool(icon.tintable));
            obj.insert(
                "viewbox".to_string(),
                Value::Array(icon.viewbox.into_iter().map(json_number).collect()),
            );
            Value::Object(obj.into_iter().collect())
        })
        .collect();

    let mut root = BTreeMap::new();
    root.insert(
        "display_name".to_string(),
        Value::String(manifest.display_name.clone()),
    );
    root.insert("icons".to_string(), Value::Array(icons_val));
    root.insert(
        "pack_id".to_string(),
        Value::String(manifest.pack_id.clone()),
    );
    root.insert(
        "schema_version".to_string(),
        Value::Number(Number::from(manifest.schema_version)),
    );
    root.insert(
        "source_type".to_string(),
        Value::String(manifest.source_type.clone()),
    );

    serde_json::to_string_pretty(&root).map_err(|e| EngineError::Internal {
        message: format!("Failed to serialize icon manifest JSON: {e}"),
    })
}

fn process_single_icon(
    pack_slug: &str,
    raw_name: &str,
    container: usvg::roxmltree::Node<'_, '_>,
    src_vb: [f32; 4],
) -> EngineResult<IngestedIcon> {
    let kind = classify_icon_kind(container);
    let tintable = kind == IconKind::Glyph;

    let mut normalized_inner = String::new();
    for child in container.children().filter(|n| n.is_element()) {
        serialize_element(child, tintable, &mut normalized_inner);
    }

    let root_paint_attrs = inherit_container_paint_attrs(container, tintable);
    let wrapped_inner = if root_paint_attrs.is_empty() {
        normalized_inner
    } else {
        let mut g = String::from("<g");
        for (k, v) in root_paint_attrs {
            let _ = write!(g, " {k}=\"{}\"", escape_xml(&v));
        }
        let _ = write!(g, ">{normalized_inner}</g>");
        g
    };

    let svg_content = wrap_normalized_svg(src_vb, &wrapped_inner);
    let file_slug = sanitize_slug(raw_name, '_', "icon");
    let kebab_name = sanitize_slug(raw_name, '-', "icon");

    let mut tag_set: BTreeSet<String> = BTreeSet::new();
    for part in kebab_name.split('-') {
        if !part.is_empty() {
            tag_set.insert(part.to_string());
        }
    }

    Ok(IngestedIcon {
        id: format!("{pack_slug}/{file_slug}"),
        name: kebab_name,
        kind,
        tintable,
        viewbox: CANONICAL_VIEWBOX,
        tags: tag_set.into_iter().collect(),
        svg_path: format!("packs/{pack_slug}/{file_slug}.svg"),
        svg_content,
    })
}

fn classify_icon_kind(container: usvg::roxmltree::Node<'_, '_>) -> IconKind {
    let mut concrete_colors: BTreeSet<String> = BTreeSet::new();
    let mut has_image = false;

    for node in container.descendants().filter(|n| n.is_element()) {
        let tag = node.tag_name().name();
        if tag == "image" {
            has_image = true;
            break;
        }
        for attr in node.attributes() {
            match attr.name() {
                "fill" | "stroke" | "stop-color" | "color" => {
                    record_color_token(attr.value(), &mut concrete_colors);
                }
                "style" => {
                    for decl in attr.value().split(';') {
                        if let Some((prop, val)) = decl.split_once(':') {
                            let p = prop.trim();
                            if matches!(p, "fill" | "stroke" | "stop-color" | "color") {
                                record_color_token(val, &mut concrete_colors);
                            }
                        }
                    }
                }
                _ => {}
            }
        }
    }

    if has_image || concrete_colors.len() > 1 {
        IconKind::Logo
    } else {
        IconKind::Glyph
    }
}

fn record_color_token(raw: &str, set: &mut BTreeSet<String>) {
    let v = raw.trim().to_ascii_lowercase();
    if v.is_empty()
        || v == "none"
        || v == "transparent"
        || v == "inherit"
        || v == "currentcolor"
        || v.starts_with("url(")
    {
        return;
    }
    let normalized = canonicalize_color(&v);
    set.insert(normalized);
}

fn canonicalize_color(v: &str) -> String {
    if let Some(hex) = v.strip_prefix('#') {
        if hex.len() == 3 {
            let mut chars = hex.chars();
            if let (Some(r), Some(g), Some(b)) = (chars.next(), chars.next(), chars.next()) {
                return format!("#{r}{r}{g}{g}{b}{b}");
            }
        }
        return format!("#{hex}");
    }
    match v {
        "black" => "#000000".to_string(),
        "white" => "#ffffff".to_string(),
        "red" => "#ff0000".to_string(),
        "green" => "#008000".to_string(),
        "blue" => "#0000ff".to_string(),
        _ => v.to_string(),
    }
}

fn inherit_container_paint_attrs(
    container: usvg::roxmltree::Node<'_, '_>,
    tintable: bool,
) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    for attr in container.attributes() {
        let name = attr.name();
        if matches!(
            name,
            "fill" | "stroke" | "stroke-width" | "stroke-linecap" | "stroke-linejoin" | "fill-rule"
        ) {
            let val = if tintable && matches!(name, "fill" | "stroke") {
                normalize_paint_to_current_color(attr.value())
            } else {
                attr.value().to_string()
            };
            out.insert(name.to_string(), val);
        }
    }
    out
}

fn serialize_element(node: usvg::roxmltree::Node<'_, '_>, tintable: bool, out: &mut String) {
    let tag = node.tag_name().name();
    let mut attrs: BTreeMap<String, String> = BTreeMap::new();
    for attr in node.attributes() {
        let name = attr.name();
        let val = if tintable && matches!(name, "fill" | "stroke" | "color" | "stop-color") {
            normalize_paint_to_current_color(attr.value())
        } else if tintable && name == "style" {
            normalize_style_attr(attr.value())
        } else {
            attr.value().to_string()
        };
        attrs.insert(name.to_string(), val);
    }

    out.push('<');
    out.push_str(tag);
    for (k, v) in &attrs {
        let _ = write!(out, " {k}=\"{}\"", escape_xml(v));
    }

    let child_elems: Vec<usvg::roxmltree::Node<'_, '_>> =
        node.children().filter(|n| n.is_element()).collect();
    if child_elems.is_empty() {
        if let Some(txt) = node.text() {
            if !txt.trim().is_empty() {
                let _ = write!(out, ">{}</{tag}>", escape_xml(txt));
                return;
            }
        }
        out.push_str("/>");
    } else {
        out.push('>');
        for ch in child_elems {
            serialize_element(ch, tintable, out);
        }
        let _ = write!(out, "</{tag}>");
    }
}

fn normalize_paint_to_current_color(raw: &str) -> String {
    let trimmed = raw.trim();
    let lower = trimmed.to_ascii_lowercase();
    if lower == "none" || lower == "transparent" || lower == "inherit" || lower.starts_with("url(")
    {
        trimmed.to_string()
    } else {
        "currentColor".to_string()
    }
}

fn normalize_style_attr(style: &str) -> String {
    let mut parts = Vec::new();
    for decl in style.split(';') {
        let trimmed = decl.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Some((prop, val)) = trimmed.split_once(':') {
            let p = prop.trim();
            if matches!(p, "fill" | "stroke" | "color" | "stop-color") {
                parts.push(format!("{p}:{}", normalize_paint_to_current_color(val)));
            } else {
                parts.push(format!("{p}:{}", val.trim()));
            }
        }
    }
    parts.join(";")
}

fn wrap_normalized_svg(src_vb: [f32; 4], inner: &str) -> String {
    let [vx, vy, vw, vh] = src_vb;
    let is_canonical = (vx - 0.0).abs() < 1e-4
        && (vy - 0.0).abs() < 1e-4
        && (vw - CANONICAL_SIZE).abs() < 1e-4
        && (vh - CANONICAL_SIZE).abs() < 1e-4;

    if is_canonical || vw <= 0.0 || vh <= 0.0 {
        format!(
            "<svg height=\"24\" viewBox=\"0 0 24 24\" width=\"24\" xmlns=\"http://www.w3.org/2000/svg\">{inner}</svg>"
        )
    } else {
        let scale = (CANONICAL_SIZE / vw).min(CANONICAL_SIZE / vh);
        let tx = (CANONICAL_SIZE - vw * scale) * 0.5 - vx * scale;
        let ty = (CANONICAL_SIZE - vh * scale) * 0.5 - vy * scale;
        let scale_str = fmt_scale(scale);
        let tx_str = fmt_f32(tx);
        let ty_str = fmt_f32(ty);
        format!(
            "<svg height=\"24\" viewBox=\"0 0 24 24\" width=\"24\" xmlns=\"http://www.w3.org/2000/svg\"><g transform=\"translate({tx_str} {ty_str}) scale({scale_str})\">{inner}</g></svg>"
        )
    }
}

fn fmt_scale(v: f32) -> String {
    let s = format!("{v:.6}");
    let trimmed = s.trim_end_matches('0').trim_end_matches('.');
    if trimmed.is_empty() {
        "0".to_string()
    } else {
        trimmed.to_string()
    }
}

fn extract_viewbox(node: usvg::roxmltree::Node<'_, '_>) -> Option<[f32; 4]> {
    if let Some(vb) = node.attribute("viewBox") {
        let nums: Vec<f32> = vb
            .split(|c: char| c.is_ascii_whitespace() || c == ',')
            .filter(|s| !s.is_empty())
            .filter_map(|s| s.parse::<f32>().ok())
            .collect();
        if nums.len() == 4 && nums.iter().all(|v| v.is_finite()) && nums[2] > 0.0 && nums[3] > 0.0 {
            return Some([nums[0], nums[1], nums[2], nums[3]]);
        }
    }
    let w = node.attribute("width").and_then(parse_svg_len);
    let h = node.attribute("height").and_then(parse_svg_len);
    if let (Some(w), Some(h)) = (w, h) {
        if w > 0.0 && h > 0.0 {
            return Some([0.0, 0.0, w, h]);
        }
    }
    None
}

fn parse_svg_len(raw: &str) -> Option<f32> {
    let trimmed = raw
        .trim()
        .trim_end_matches("px")
        .trim_end_matches("pt")
        .trim();
    trimmed.parse::<f32>().ok().filter(|v| v.is_finite())
}

fn sanitize_slug(raw: &str, sep: char, fallback: &str) -> String {
    let mut out = String::new();
    let mut last_sep = true;
    for ch in raw.trim().chars() {
        if ch.is_ascii_alphanumeric() {
            out.push(ch.to_ascii_lowercase());
            last_sep = false;
        } else if !last_sep {
            out.push(sep);
            last_sep = true;
        }
    }
    while out.ends_with(sep) {
        out.pop();
    }
    if out.is_empty() {
        fallback.to_string()
    } else {
        out
    }
}

fn json_number(v: f32) -> Value {
    let safe = if v.is_finite() { v } else { 0.0 };
    if (safe - safe.round()).abs() < 1e-4 {
        Value::Number(Number::from(safe.round() as i64))
    } else {
        let rounded = ((safe as f64) * 100.0).round() / 100.0;
        Number::from_f64(rounded)
            .map(Value::Number)
            .unwrap_or_else(|| Value::Number(Number::from(0)))
    }
}
