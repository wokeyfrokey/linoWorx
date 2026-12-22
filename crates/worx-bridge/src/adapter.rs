use crate::normalize::round2;
use worx_core::{
    DisplayMode, EngineError, EngineResult, FlexDirectionKind, GridTrack, SerializedNode,
};

/// Pluggable target-stack codegen guidance adapter for OpenCode handoff bundles.
pub trait TargetStackAdapter: Send + Sync {
    fn stack_name(&self) -> &'static str;
    fn layout_hint(&self, node: &SerializedNode) -> String;
    fn token_snippet(&self, token_name: &str, value: &str) -> String;
    fn component_guidance(&self) -> &'static str;
}

/// Jetpack Compose (Kotlin) target adapter.
pub struct ComposeAdapter;

/// Qt Quick (QML) target adapter.
pub struct QmlAdapter;

/// Godot 4 (GDScript / Control tree) target adapter.
pub struct GodotAdapter;

/// Web (HTML / CSS) target adapter.
pub struct WebAdapter;

/// Resolves a `TargetStackAdapter` by stack identifier (case-insensitive).
pub fn adapter_for_stack(stack: &str) -> EngineResult<Box<dyn TargetStackAdapter>> {
    match stack.trim().to_ascii_lowercase().as_str() {
        "compose" => Ok(Box::new(ComposeAdapter)),
        "qml" => Ok(Box::new(QmlAdapter)),
        "godot" => Ok(Box::new(GodotAdapter)),
        "web" => Ok(Box::new(WebAdapter)),
        other => Err(EngineError::InvalidInput {
            message: format!(
                "Unsupported target stack '{other}'. Expected one of: compose, qml, godot, web"
            ),
        }),
    }
}

impl TargetStackAdapter for ComposeAdapter {
    fn stack_name(&self) -> &'static str {
        "compose"
    }

    fn layout_hint(&self, node: &SerializedNode) -> String {
        let p = &node.layout.padding;
        let pad = format!(
            "Modifier.padding(start = {:.2}.dp, top = {:.2}.dp, end = {:.2}.dp, bottom = {:.2}.dp)",
            round2(p.left),
            round2(p.top),
            round2(p.right),
            round2(p.bottom)
        );
        match node.layout.display {
            DisplayMode::Flex => match node.layout.flex_direction {
                FlexDirectionKind::Row | FlexDirectionKind::RowReverse => format!(
                    "Row(horizontalArrangement = Arrangement.spacedBy({:.2}.dp), modifier = {pad})",
                    round2(node.layout.gap_col)
                ),
                FlexDirectionKind::Column | FlexDirectionKind::ColumnReverse => format!(
                    "Column(verticalArrangement = Arrangement.spacedBy({:.2}.dp), modifier = {pad})",
                    round2(node.layout.gap_row)
                ),
            },
            DisplayMode::Grid => {
                let cols = node.layout.grid_columns.len().max(1);
                format!(
                    "LazyVerticalGrid(columns = GridCells.Fixed({cols}), verticalArrangement = Arrangement.spacedBy({:.2}.dp), horizontalArrangement = Arrangement.spacedBy({:.2}.dp), modifier = {pad})",
                    round2(node.layout.gap_row),
                    round2(node.layout.gap_col)
                )
            }
            DisplayMode::Block | DisplayMode::None => format!(
                "Box(modifier = Modifier.size({:.2}.dp, {:.2}.dp).padding(start = {:.2}.dp, top = {:.2}.dp, end = {:.2}.dp, bottom = {:.2}.dp))",
                round2(node.bounds.width),
                round2(node.bounds.height),
                round2(p.left),
                round2(p.top),
                round2(p.right),
                round2(p.bottom)
            ),
        }
    }

    fn token_snippet(&self, token_name: &str, value: &str) -> String {
        let ident = to_camel_ident(token_name);
        let trimmed = value.trim();
        if let Some(argb) = parse_hex_color(trimmed) {
            format!("val {ident} = Color(0x{argb:08X})")
        } else if let Some(num) = parse_px_or_dp(trimmed) {
            format!("val {ident} = {num}.dp")
        } else {
            format!("const val {ident} = \"{}\"", escape_string_literal(trimmed))
        }
    }

    fn component_guidance(&self) -> &'static str {
        "Implement layouts declaratively in Jetpack Compose using Row, Column, Box, and LazyVerticalGrid with dp units, Modifier chains, and shared theme tokens. Avoid duplicating layout math in imperative code."
    }
}

impl TargetStackAdapter for QmlAdapter {
    fn stack_name(&self) -> &'static str {
        "qml"
    }

    fn layout_hint(&self, node: &SerializedNode) -> String {
        let p = &node.layout.padding;
        match node.layout.display {
            DisplayMode::Flex => match node.layout.flex_direction {
                FlexDirectionKind::Row | FlexDirectionKind::RowReverse => format!(
                    "RowLayout {{ spacing: {:.2}; Layout.leftMargin: {:.2}; Layout.topMargin: {:.2}; Layout.rightMargin: {:.2}; Layout.bottomMargin: {:.2} }}",
                    round2(node.layout.gap_col),
                    round2(p.left),
                    round2(p.top),
                    round2(p.right),
                    round2(p.bottom)
                ),
                FlexDirectionKind::Column | FlexDirectionKind::ColumnReverse => format!(
                    "ColumnLayout {{ spacing: {:.2}; Layout.leftMargin: {:.2}; Layout.topMargin: {:.2}; Layout.rightMargin: {:.2}; Layout.bottomMargin: {:.2} }}",
                    round2(node.layout.gap_row),
                    round2(p.left),
                    round2(p.top),
                    round2(p.right),
                    round2(p.bottom)
                ),
            },
            DisplayMode::Grid => {
                let cols = node.layout.grid_columns.len().max(1);
                format!(
                    "GridLayout {{ columns: {cols}; rowSpacing: {:.2}; columnSpacing: {:.2} }}",
                    round2(node.layout.gap_row),
                    round2(node.layout.gap_col)
                )
            }
            DisplayMode::Block | DisplayMode::None => format!(
                "Item {{ implicitWidth: {:.2}; implicitHeight: {:.2} }}",
                round2(node.bounds.width),
                round2(node.bounds.height)
            ),
        }
    }

    fn token_snippet(&self, token_name: &str, value: &str) -> String {
        let ident = to_camel_ident(token_name);
        let trimmed = value.trim();
        if parse_hex_color(trimmed).is_some() {
            format!(
                "readonly property color {ident}: \"{}\"",
                escape_string_literal(trimmed)
            )
        } else if let Some(num) = parse_px_or_dp(trimmed) {
            format!("readonly property real {ident}: {num}")
        } else {
            format!(
                "readonly property string {ident}: \"{}\"",
                escape_string_literal(trimmed)
            )
        }
    }

    fn component_guidance(&self) -> &'static str {
        "Implement views using QtQuick.Layouts (RowLayout, ColumnLayout, GridLayout) and Item anchors. Bind design tokens through readonly property declarations inside a shared QML Theme singleton."
    }
}

impl TargetStackAdapter for GodotAdapter {
    fn stack_name(&self) -> &'static str {
        "godot"
    }

    fn layout_hint(&self, node: &SerializedNode) -> String {
        let p = &node.layout.padding;
        match node.layout.display {
            DisplayMode::Flex => match node.layout.flex_direction {
                FlexDirectionKind::Row | FlexDirectionKind::RowReverse => format!(
                    "HBoxContainer (theme_override_constants/separation = {:.2}, margins = [{:.2}, {:.2}, {:.2}, {:.2}])",
                    round2(node.layout.gap_col),
                    round2(p.left),
                    round2(p.top),
                    round2(p.right),
                    round2(p.bottom)
                ),
                FlexDirectionKind::Column | FlexDirectionKind::ColumnReverse => format!(
                    "VBoxContainer (theme_override_constants/separation = {:.2}, margins = [{:.2}, {:.2}, {:.2}, {:.2}])",
                    round2(node.layout.gap_row),
                    round2(p.left),
                    round2(p.top),
                    round2(p.right),
                    round2(p.bottom)
                ),
            },
            DisplayMode::Grid => {
                let cols = node.layout.grid_columns.len().max(1);
                format!(
                    "GridContainer (columns = {cols}, h_separation = {:.2}, v_separation = {:.2})",
                    round2(node.layout.gap_col),
                    round2(node.layout.gap_row)
                )
            }
            DisplayMode::Block | DisplayMode::None => format!(
                "Control (custom_minimum_size = Vector2({:.2}, {:.2}))",
                round2(node.bounds.width),
                round2(node.bounds.height)
            ),
        }
    }

    fn token_snippet(&self, token_name: &str, value: &str) -> String {
        let ident = to_screaming_snake_ident(token_name);
        let trimmed = value.trim();
        if parse_hex_color(trimmed).is_some() {
            format!(
                "const {ident}: Color = Color(\"{}\")",
                escape_string_literal(trimmed)
            )
        } else if let Some(num) = parse_px_or_dp(trimmed) {
            format!("const {ident}: float = {num}")
        } else {
            format!(
                "const {ident}: String = \"{}\"",
                escape_string_literal(trimmed)
            )
        }
    }

    fn component_guidance(&self) -> &'static str {
        "Compose UI trees with Godot 4 Control nodes (HBoxContainer, VBoxContainer, GridContainer, MarginContainer) and Theme overrides. Keep exported dimensions mapped to custom_minimum_size and container separation constants."
    }
}

impl TargetStackAdapter for WebAdapter {
    fn stack_name(&self) -> &'static str {
        "web"
    }

    fn layout_hint(&self, node: &SerializedNode) -> String {
        let p = &node.layout.padding;
        let pad = format!(
            "padding: {:.2}px {:.2}px {:.2}px {:.2}px;",
            round2(p.top),
            round2(p.right),
            round2(p.bottom),
            round2(p.left)
        );
        match node.layout.display {
            DisplayMode::Flex => {
                let dir = match node.layout.flex_direction {
                    FlexDirectionKind::Row => "row",
                    FlexDirectionKind::Column => "column",
                    FlexDirectionKind::RowReverse => "row-reverse",
                    FlexDirectionKind::ColumnReverse => "column-reverse",
                };
                format!(
                    "display: flex; flex-direction: {dir}; gap: {:.2}px {:.2}px; {pad}",
                    round2(node.layout.gap_row),
                    round2(node.layout.gap_col)
                )
            }
            DisplayMode::Grid => {
                let tracks = if node.layout.grid_columns.is_empty() {
                    "auto".to_string()
                } else {
                    node.layout
                        .grid_columns
                        .iter()
                        .copied()
                        .map(format_css_track)
                        .collect::<Vec<_>>()
                        .join(" ")
                };
                format!(
                    "display: grid; grid-template-columns: {tracks}; gap: {:.2}px {:.2}px; {pad}",
                    round2(node.layout.gap_row),
                    round2(node.layout.gap_col)
                )
            }
            DisplayMode::Block => format!(
                "display: block; width: {:.2}px; height: {:.2}px; {pad}",
                round2(node.bounds.width),
                round2(node.bounds.height)
            ),
            DisplayMode::None => "display: none;".to_string(),
        }
    }

    fn token_snippet(&self, token_name: &str, value: &str) -> String {
        let kebab = to_kebab_token(token_name);
        format!("--{kebab}: {};", value.trim())
    }

    fn component_guidance(&self) -> &'static str {
        "Implement components with semantic HTML and CSS custom properties declared under :root. Use Flexbox and CSS Grid rules directly mirroring spec.css and preserve responsive sizing where appropriate."
    }
}

fn format_css_track(track: GridTrack) -> String {
    match track {
        GridTrack::Px { value } => format!("{:.2}px", round2(value)),
        GridTrack::Fr { value } => format!("{:.2}fr", round2(value)),
        GridTrack::Percent { value } => format!("{:.2}%", round2(value)),
        GridTrack::Auto => "auto".to_string(),
    }
}

fn split_token_words(token_name: &str) -> Vec<String> {
    let trimmed = token_name.trim().trim_start_matches('-');
    let mut words = Vec::new();
    let mut current = String::new();
    for ch in trimmed.chars() {
        if ch.is_ascii_alphanumeric() {
            current.push(ch.to_ascii_lowercase());
        } else if !current.is_empty() {
            words.push(std::mem::take(&mut current));
        }
    }
    if !current.is_empty() {
        words.push(current);
    }
    if words.is_empty() {
        words.push("token".to_string());
    }
    words
}

fn to_camel_ident(token_name: &str) -> String {
    let words = split_token_words(token_name);
    let mut out = String::new();
    for (idx, word) in words.iter().enumerate() {
        if idx == 0 {
            if word.starts_with(|c: char| c.is_ascii_digit()) {
                out.push('_');
            }
            out.push_str(word);
        } else {
            let mut chars = word.chars();
            if let Some(first) = chars.next() {
                out.push(first.to_ascii_uppercase());
                out.push_str(chars.as_str());
            }
        }
    }
    out
}

fn to_screaming_snake_ident(token_name: &str) -> String {
    let joined = split_token_words(token_name)
        .into_iter()
        .map(|w| w.to_ascii_uppercase())
        .collect::<Vec<_>>()
        .join("_");
    if joined.starts_with(|c: char| c.is_ascii_digit()) {
        format!("TOKEN_{joined}")
    } else {
        joined
    }
}

fn to_kebab_token(token_name: &str) -> String {
    split_token_words(token_name).join("-")
}

fn parse_hex_color(value: &str) -> Option<u32> {
    let hex = value.strip_prefix('#')?;
    match hex.len() {
        6 => u32::from_str_radix(hex, 16)
            .ok()
            .map(|rgb| 0xFF00_0000 | rgb),
        8 => u32::from_str_radix(hex, 16).ok(),
        _ => None,
    }
}

fn parse_px_or_dp(value: &str) -> Option<String> {
    let stripped = value
        .strip_suffix("px")
        .or_else(|| value.strip_suffix("dp"))?
        .trim();
    let parsed = stripped.parse::<f32>().ok()?;
    if !parsed.is_finite() {
        return None;
    }
    Some(format!("{:.2}", round2(parsed)))
}

fn escape_string_literal(value: &str) -> String {
    value
        .replace('\\', "\\\\")
        .replace('"', "\\\"")
        .replace('\n', "\\n")
        .replace('\r', "\\r")
}
