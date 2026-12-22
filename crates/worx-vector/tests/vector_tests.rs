use worx_core::{
    AnchorType, CanvasGuide, EngineError, FlowConnectorStyle, GuideOrientation, NodeKind,
    PathAnchor, Point2D, ReadyStatus, Rect, RedlineNote, Scene, ShapeKind, SliceData, SliceFormat,
    StoryboardCaption, StrokeCap, StrokeJoin, TextData, VectorPathData, WidthStop,
};
use worx_render_ir::path_verb;
use worx_vector::icon_ingest::{ingest_svg_asset, serialize_manifest_json, IconKind};
use worx_vector::svg_io::{export_scene_svg, import_svg_to_scene};
use worx_vector::{
    boolean_op, edit_anchor, expand_stroke, offset_path, set_anchor_corner_radius,
    shape_to_binary_path, vector_path_to_binary_path, BooleanOp, SUBPATH_BREAK_MARKER,
};

fn rect_path(x: f32, y: f32, w: f32, h: f32, ccw: bool) -> VectorPathData {
    let pts = if ccw {
        [(x, y), (x, y + h), (x + w, y + h), (x + w, y)]
    } else {
        [(x, y), (x + w, y), (x + w, y + h), (x, y + h)]
    };
    VectorPathData {
        anchors: pts
            .into_iter()
            .map(|(px, py)| PathAnchor {
                x: px,
                y: py,
                handle_in: None,
                handle_out: None,
                anchor_type: AnchorType::Sharp,
                corner_radius: 0.0,
            })
            .collect(),
        closed: true,
        width_stops: Vec::new(),
        stroke_cap: StrokeCap::Butt,
        stroke_join: StrokeJoin::Miter,
        miter_limit: 4.0,
    }
}

fn total_abs_area(path: &VectorPathData) -> f32 {
    let mut subpaths: Vec<Vec<(f64, f64)>> = Vec::new();
    let mut current: Vec<(f64, f64)> = Vec::new();
    for (i, a) in path.anchors.iter().enumerate() {
        if i > 0
            && a.corner_radius < 0.0
            && (a.corner_radius - SUBPATH_BREAK_MARKER).abs() < 1e-3
            && !current.is_empty()
        {
            subpaths.push(std::mem::take(&mut current));
        }
        current.push((a.x as f64, a.y as f64));
    }
    if !current.is_empty() {
        subpaths.push(current);
    }

    // Use signed area sum (holes carry opposite winding) so donut/multi-subpath areas match exact geometry.
    let mut signed_sum = 0.0_f64;
    for ring in &subpaths {
        if ring.len() < 3 {
            continue;
        }
        let mut s = 0.0_f64;
        for i in 0..ring.len() {
            let (x0, y0) = ring[i];
            let (x1, y1) = ring[(i + 1) % ring.len()];
            s += x0 * y1 - x1 * y0;
        }
        signed_sum += s * 0.5;
    }
    signed_sum.abs() as f32
}

fn count_subpaths(path: &VectorPathData) -> usize {
    if path.anchors.is_empty() {
        return 0;
    }
    1 + path
        .anchors
        .iter()
        .skip(1)
        .filter(|a| a.corner_radius < 0.0 && (a.corner_radius - SUBPATH_BREAK_MARKER).abs() < 1e-3)
        .count()
}

#[test]
fn all_five_shapes_and_vector_path_produce_valid_binary_paths() {
    let bounds = Rect::new(10.0, 20.0, 120.0, 80.0);
    let shapes = [
        ShapeKind::Rectangle {
            corner_radii: [8.0, 16.0, 4.0, 12.0],
        },
        ShapeKind::Ellipse,
        ShapeKind::Polygon {
            sides: 6,
            corner_radius: 6.0,
        },
        ShapeKind::Star {
            points: 5,
            inner_ratio: 0.45,
        },
        ShapeKind::Arrow {
            head_width: 48.0,
            head_length: 36.0,
        },
    ];

    for (idx, shape) in shapes.iter().enumerate() {
        let bp = shape_to_binary_path(idx as u64 + 1, 7, shape, bounds, 1.5);
        assert!(bp.validate(), "shape {idx} must emit valid BinaryPath");
        assert_eq!(bp.node_id, idx as u64 + 1);
        assert_eq!(bp.geom_rev, 7);
        assert!(
            bp.verbs.contains(&path_verb::MOVE_TO) && bp.verbs.contains(&path_verb::CLOSE),
            "shape {idx} must be a closed subpath"
        );
    }

    // Per-corner rounded rectangle should emit cubic curves.
    let rr = shape_to_binary_path(1, 1, &shapes[0], bounds, 1.0);
    assert!(rr.verbs.contains(&path_verb::CUBIC_TO));

    // Compact path without width stops preserves exact cubic verb without flattening.
    let mut curve = VectorPathData {
        anchors: vec![
            PathAnchor {
                x: 0.0,
                y: 0.0,
                handle_in: None,
                handle_out: Some(Point2D { x: 20.0, y: -30.0 }),
                anchor_type: AnchorType::Smooth,
                corner_radius: 0.0,
            },
            PathAnchor {
                x: 100.0,
                y: 0.0,
                handle_in: Some(Point2D { x: 80.0, y: -30.0 }),
                handle_out: None,
                anchor_type: AnchorType::Smooth,
                corner_radius: 0.0,
            },
        ],
        closed: false,
        width_stops: Vec::new(),
        stroke_cap: StrokeCap::Butt,
        stroke_join: StrokeJoin::Miter,
        miter_limit: 4.0,
    };
    let compact = vector_path_to_binary_path(99, 3, &curve, 4.0, 2.0);
    assert!(compact.validate());
    assert_eq!(compact.verbs, vec![path_verb::MOVE_TO, path_verb::CUBIC_TO]);

    // Adding width stops switches to variable-width flattened contour.
    curve.width_stops = vec![
        WidthStop::clamped(0.0, 1.0, 1.0),
        WidthStop::clamped(0.5, 10.0, 4.0),
        WidthStop::clamped(1.0, 1.0, 1.0),
    ];
    let var_low_zoom = vector_path_to_binary_path(99, 4, &curve, 4.0, 0.25);
    let var_high_zoom = vector_path_to_binary_path(99, 4, &curve, 4.0, 4.0);
    assert!(var_low_zoom.validate());
    assert!(var_high_zoom.validate());
    assert!(var_low_zoom.verbs.contains(&path_verb::CLOSE));
    assert!(
        var_high_zoom.verbs.len() >= var_low_zoom.verbs.len(),
        "higher zoom should flatten with tighter tolerance"
    );

    // Degenerate bounds return empty valid BinaryPath.
    let empty = shape_to_binary_path(
        1,
        1,
        &ShapeKind::Ellipse,
        Rect::new(0.0, 0.0, 0.0, 10.0),
        1.0,
    );
    assert!(empty.validate());
    assert!(empty.verbs.is_empty());
}

#[test]
fn edit_anchor_sharp_smooth_smart_and_corner_radius() {
    let mut path = rect_path(0.0, 0.0, 100.0, 100.0, false);

    // Smart computes balanced collinear neighbor tangents.
    edit_anchor(&mut path, 1, 100.0, 0.0, AnchorType::Smart, None, None).expect("smart");
    let a1 = &path.anchors[1];
    assert_eq!(a1.anchor_type, AnchorType::Smart);
    let h_in = a1.handle_in.expect("smart handle_in");
    let h_out = a1.handle_out.expect("smart handle_out");
    let v_in = (h_in.x - a1.x, h_in.y - a1.y);
    let v_out = (h_out.x - a1.x, h_out.y - a1.y);
    let dot = v_in.0 * v_out.0 + v_in.1 * v_out.1;
    assert!(dot < 0.0, "smart handles must oppose each other");
    let cross = (v_in.0 * v_out.1 - v_in.1 * v_out.0).abs();
    assert!(cross < 1e-3, "smart handles must be collinear");

    // Smooth aligns opposite handle collinearly while preserving its existing length.
    edit_anchor(
        &mut path,
        1,
        100.0,
        0.0,
        AnchorType::Smooth,
        Some(Point2D { x: 80.0, y: 0.0 }),
        Some(Point2D { x: 100.0, y: 40.0 }),
    )
    .expect("smooth");
    let a1 = &path.anchors[1];
    let hi = a1.handle_in.expect("smooth handle_in");
    let ho = a1.handle_out.expect("smooth handle_out");
    assert!((ho.x - 100.0).abs() < 1e-4 && (ho.y - 40.0).abs() < 1e-4);
    let len_in = ((hi.x - 100.0).powi(2) + (hi.y - 0.0).powi(2)).sqrt();
    assert!(
        (len_in - 20.0).abs() < 1e-3,
        "handle_in length must be preserved"
    );
    assert!((hi.x - 100.0).abs() < 1e-3 && (hi.y - (-20.0)).abs() < 1e-3);

    // Sharp clears omitted handles.
    edit_anchor(&mut path, 1, 110.0, 5.0, AnchorType::Sharp, None, None).expect("sharp clear");
    assert_eq!(path.anchors[1].handle_in, None);
    assert_eq!(path.anchors[1].handle_out, None);

    // Sharp keeps explicitly supplied cusp handles independent.
    let c_in = Point2D { x: 90.0, y: 5.0 };
    let c_out = Point2D { x: 110.0, y: 30.0 };
    edit_anchor(
        &mut path,
        1,
        110.0,
        5.0,
        AnchorType::Sharp,
        Some(c_in),
        Some(c_out),
    )
    .expect("sharp cusp");
    assert_eq!(path.anchors[1].handle_in, Some(c_in));
    assert_eq!(path.anchors[1].handle_out, Some(c_out));

    // Corner radius clamping and rounded emission.
    let mut sq = rect_path(0.0, 0.0, 100.0, 100.0, false);
    set_anchor_corner_radius(&mut sq, 0, -5.0).expect("clamp negative");
    assert_eq!(sq.anchors[0].corner_radius, 0.0);
    set_anchor_corner_radius(&mut sq, 0, f32::NAN).expect("clamp nan");
    assert_eq!(sq.anchors[0].corner_radius, 0.0);
    set_anchor_corner_radius(&mut sq, 0, 16.0).expect("set valid radius");
    assert_eq!(sq.anchors[0].corner_radius, 16.0);
    let bp = vector_path_to_binary_path(1, 1, &sq, 0.0, 1.0);
    assert!(bp.validate());
    assert!(bp.verbs.contains(&path_verb::CUBIC_TO));

    // Out-of-bounds index fails cleanly.
    assert!(matches!(
        set_anchor_corner_radius(&mut sq, 99, 4.0),
        Err(EngineError::InvalidInput { .. })
    ));
}

#[test]
fn expand_stroke_variable_width_clamping_and_degenerate_fallback() {
    let mut spine = VectorPathData {
        anchors: vec![
            PathAnchor {
                x: 0.0,
                y: 50.0,
                handle_in: None,
                handle_out: None,
                anchor_type: AnchorType::Sharp,
                corner_radius: 0.0,
            },
            PathAnchor {
                x: 100.0,
                y: 50.0,
                handle_in: None,
                handle_out: None,
                anchor_type: AnchorType::Sharp,
                corner_radius: 0.0,
            },
        ],
        closed: false,
        width_stops: vec![
            WidthStop {
                t: 0.0,
                left_width: 2.0,
                right_width: 2.0,
            },
            WidthStop {
                t: 0.5,
                left_width: 12.0,
                right_width: 6.0,
            },
            WidthStop {
                t: 1.0,
                left_width: 2.0,
                right_width: 2.0,
            },
        ],
        stroke_cap: StrokeCap::Butt,
        stroke_join: StrokeJoin::Miter,
        miter_limit: 4.0,
    };

    let expanded = expand_stroke(&spine, 4.0).expect("expand normal variable width");
    assert!(expanded.closed);
    assert!(expanded.width_stops.is_empty());
    let area = total_abs_area(&expanded);
    // Two trapezoids: length 50 each, avg total width (4 + 18)/2 = 11 -> total area ~1100.
    assert!(
        (area - 1100.0).abs() < 25.0,
        "expected ~1100 area, got {area}"
    );

    // Negative / NaN widths clamp cleanly to >= 0.0 and fall back to uniform stroke without panicking.
    spine.width_stops = vec![
        WidthStop {
            t: 0.0,
            left_width: -10.0,
            right_width: f32::NAN,
        },
        WidthStop {
            t: 1.0,
            left_width: f32::NEG_INFINITY,
            right_width: -3.0,
        },
    ];
    let fallback = expand_stroke(&spine, 8.0).expect("clamped fallback");
    assert!(fallback.closed);
    assert!(fallback
        .anchors
        .iter()
        .all(|a| a.x.is_finite() && a.y.is_finite()));
    assert!(total_abs_area(&fallback) > 100.0);

    // Zero-length degenerate spine triggers clean uniform fallback without panicking.
    let degen = VectorPathData {
        anchors: vec![
            PathAnchor {
                x: 25.0,
                y: 25.0,
                handle_in: None,
                handle_out: None,
                anchor_type: AnchorType::Sharp,
                corner_radius: 0.0,
            },
            PathAnchor {
                x: 25.0,
                y: 25.0,
                handle_in: None,
                handle_out: None,
                anchor_type: AnchorType::Sharp,
                corner_radius: 0.0,
            },
        ],
        closed: false,
        width_stops: vec![WidthStop {
            t: 0.5,
            left_width: 5.0,
            right_width: 5.0,
        }],
        stroke_cap: StrokeCap::Round,
        stroke_join: StrokeJoin::Round,
        miter_limit: 4.0,
    };
    let degen_out = expand_stroke(&degen, 6.0).expect("degenerate fallback");
    assert!(degen_out.closed);
    assert!(degen_out.anchors.len() >= 3);
    assert!(total_abs_area(&degen_out) > 1.0);
}

#[test]
fn boolean_ops_overlapping_collinear_donut_and_disjoint() {
    // Two overlapping 100x100 squares sharing the exact same Y span [0, 100] (collinear top & bottom edges!).
    let a = rect_path(0.0, 0.0, 100.0, 100.0, false);
    let b = rect_path(50.0, 0.0, 100.0, 100.0, false);

    let union = boolean_op(&a, &b, BooleanOp::Union).expect("union");
    assert!((total_abs_area(&union) - 15000.0).abs() < 10.0);

    let sub = boolean_op(&a, &b, BooleanOp::Subtract).expect("subtract");
    assert!((total_abs_area(&sub) - 5000.0).abs() < 10.0);

    let inter = boolean_op(&a, &b, BooleanOp::Intersect).expect("intersect");
    assert!((total_abs_area(&inter) - 5000.0).abs() < 10.0);

    let excl = boolean_op(&a, &b, BooleanOp::Exclude).expect("exclude");
    assert_eq!(count_subpaths(&excl), 2);
    assert!((total_abs_area(&excl) - 10000.0).abs() < 10.0);

    // Concentric donut subtraction produces 2 subpaths (outer + inner hole with opposite winding).
    let inner = rect_path(25.0, 25.0, 50.0, 50.0, false);
    let donut = boolean_op(&a, &inner, BooleanOp::Subtract).expect("donut");
    assert_eq!(count_subpaths(&donut), 2);
    assert!((total_abs_area(&donut) - 7500.0).abs() < 10.0);

    // Non-overlapping Union merges both subpaths cleanly.
    let far = rect_path(200.0, 0.0, 50.0, 50.0, false);
    let merged = boolean_op(&a, &far, BooleanOp::Union).expect("disjoint union");
    assert_eq!(count_subpaths(&merged), 2);
    let merged_bp = vector_path_to_binary_path(1, 1, &merged, 0.0, 1.0);
    assert!(merged_bp.validate());
    let move_count = merged_bp
        .verbs
        .iter()
        .filter(|&&v| v == path_verb::MOVE_TO)
        .count();
    assert_eq!(move_count, 2);

    // Non-overlapping Intersect returns EmptyBooleanResult without panicking.
    let err = boolean_op(&a, &far, BooleanOp::Intersect).expect_err("disjoint intersect");
    assert_eq!(err, EngineError::EmptyBooleanResult);

    // Also verify Enum serde round-trip.
    let serialized = serde_json::to_string(&BooleanOp::Exclude).expect("serialize");
    let decoded: BooleanOp = serde_json::from_str(&serialized).expect("deserialize");
    assert_eq!(decoded, BooleanOp::Exclude);
}

#[test]
fn offset_path_expands_and_contracts_both_windings() {
    for ccw in [false, true] {
        let rect = rect_path(10.0, 10.0, 100.0, 60.0, ccw);
        let expanded = offset_path(&rect, 10.0).expect("expand rect");
        assert!(expanded.closed);
        assert!(
            (total_abs_area(&expanded) - 120.0 * 80.0).abs() < 20.0,
            "ccw={ccw}: expected expanded area ~9600, got {}",
            total_abs_area(&expanded)
        );

        let contracted = offset_path(&rect, -10.0).expect("contract rect");
        assert!(contracted.closed);
        assert!(
            (total_abs_area(&contracted) - 80.0 * 40.0).abs() < 20.0,
            "ccw={ccw}: expected contracted area ~3200, got {}",
            total_abs_area(&contracted)
        );

        // Contracting beyond half-height collapses contour cleanly.
        let collapsed = offset_path(&rect, -40.0);
        assert_eq!(collapsed, Err(EngineError::EmptyBooleanResult));
    }

    // Round join expands corner area smoothly.
    let mut round_rect = rect_path(0.0, 0.0, 100.0, 100.0, false);
    round_rect.stroke_join = StrokeJoin::Round;
    let rounded = offset_path(&round_rect, 10.0).expect("round offset");
    let expected = 100.0 * 100.0 + 4.0 * 100.0 * 10.0 + std::f32::consts::PI * 10.0 * 10.0;
    assert!((total_abs_area(&rounded) - expected).abs() < 60.0);
}

#[test]
fn svg_io_import_error_and_deterministic_golden_export() {
    let mut scene = Scene::new();
    let sample_svg = r##"<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100">
        <rect id="card" x="10" y="20" width="50" height="30" fill="#ff0000" stroke="#0000ff" stroke-width="2"/>
    </svg>"##;
    let imported = import_svg_to_scene(sample_svg, &mut scene, None, 100).expect("import svg");
    assert_eq!(imported.len(), 1);
    let key = scene.key_for_id(imported[0]).expect("key");
    assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFFFF_0000));
    assert_eq!(
        scene.warm[key].resolved_style.stroke_argb,
        Some(0xFF00_00FF)
    );
    assert!((scene.warm[key].resolved_style.stroke_width - 2.0).abs() < 1e-3);

    // Invalid SVG returns EngineError::SvgError.
    let err = import_svg_to_scene("<svg><unclosed>", &mut scene, None, 200).expect_err("bad svg");
    assert!(matches!(err, EngineError::SvgError { .. }));

    // Golden deterministic export test ensuring Annotation, Slice, guides, connectors, captions, and hidden nodes are excluded.
    let mut export_scene = Scene::new();
    let artboard = export_scene
        .create_node(
            "Home Screen",
            NodeKind::Artboard {
                display_scale: 1.0,
                background_argb: 0xFFFF_FFFF,
                ready_status: ReadyStatus::Ready,
            },
            None,
            Rect::new(0.0, 0.0, 200.0, 100.0),
            10,
        )
        .expect("artboard");

    let box_id = export_scene
        .create_node(
            "PrimaryBox",
            NodeKind::Shape(ShapeKind::Rectangle {
                corner_radii: [0.0; 4],
            }),
            Some(artboard),
            Rect::new(10.0, 15.0, 80.0, 40.0),
            20,
        )
        .expect("box");
    export_scene
        .set_fill_argb(box_id, Some(0xFF0A_84FF), None, 21)
        .expect("fill");

    let label_id = export_scene
        .create_node(
            "Title",
            NodeKind::Text(TextData {
                text: "Hello & <World>".to_string(),
                font_family: "sans-serif".to_string(),
                font_size: 16.0,
                font_weight: 600,
                ..TextData::default()
            }),
            Some(artboard),
            Rect::new(10.0, 65.0, 120.0, 20.0),
            22,
        )
        .expect("label");

    let hidden_id = export_scene
        .create_node(
            "HiddenSecret",
            NodeKind::Shape(ShapeKind::Ellipse),
            Some(artboard),
            Rect::new(0.0, 0.0, 10.0, 10.0),
            23,
        )
        .expect("hidden");
    export_scene
        .set_visibility_lock(hidden_id, false, false, 24)
        .expect("hide");

    export_scene
        .create_node(
            "RedlinePin1",
            NodeKind::Annotation(RedlineNote {
                pin_number: 1,
                note: "DO_NOT_EXPORT_PIN".to_string(),
                ..RedlineNote::default()
            }),
            Some(artboard),
            Rect::new(5.0, 5.0, 20.0, 20.0),
            25,
        )
        .expect("annotation");

    export_scene
        .create_node(
            "SliceExport1",
            NodeKind::Slice(SliceData {
                format: SliceFormat::Svg,
                scale: 1.0,
                export_name: "DO_NOT_EXPORT_SLICE".to_string(),
                target_node_id: Some(box_id),
            }),
            Some(artboard),
            Rect::new(10.0, 15.0, 80.0, 40.0),
            26,
        )
        .expect("slice");

    export_scene.guides.push(CanvasGuide {
        id: 1,
        orientation: GuideOrientation::Vertical,
        position: 50.0,
        artboard_id: Some(artboard),
    });
    export_scene
        .add_flow_connector(
            box_id,
            label_id,
            "DO_NOT_EXPORT_FLOW",
            FlowConnectorStyle::HappyPath,
        )
        .expect("connector");
    export_scene
        .set_caption(StoryboardCaption {
            node_id: artboard,
            title: "DO_NOT_EXPORT_CAPTION".to_string(),
            ..StoryboardCaption::default()
        })
        .expect("caption");

    let svg = export_scene_svg(&export_scene, Some(artboard)).expect("export svg");
    let expected = concat!(
        "<svg height=\"100.00\" viewBox=\"0.00 0.00 200.00 100.00\" width=\"200.00\" xmlns=\"http://www.w3.org/2000/svg\">\n",
        "  <g id=\"Home_Screen\">\n",
        "    <rect fill=\"#ffffff\" height=\"100.00\" width=\"200.00\" x=\"0.00\" y=\"0.00\"/>\n",
        "    <path d=\"M 10.00 15.00 L 90.00 15.00 L 90.00 55.00 L 10.00 55.00 Z\" fill=\"#0a84ff\" id=\"PrimaryBox\"/>\n",
        "    <text fill=\"#000000\" font-family=\"sans-serif\" font-size=\"16.00\" font-weight=\"600\" id=\"Title\" x=\"10.00\" y=\"81.00\">Hello &amp; &lt;World&gt;</text>\n",
        "  </g>\n",
        "</svg>\n",
    );
    assert_eq!(svg, expected);
    assert!(!svg.contains("HiddenSecret"));
    assert!(!svg.contains("RedlinePin1"));
    assert!(!svg.contains("SliceExport1"));
    assert!(!svg.contains("DO_NOT_EXPORT"));
}

#[test]
fn icon_ingest_sprite_normalization_classification_and_golden_manifest() {
    let sprite = r##"<svg xmlns="http://www.w3.org/2000/svg" style="display:none">
        <symbol id="node-magnet" viewBox="0 0 256 256">
            <path d="M40 40 H216 V216" fill="none" stroke="#111111" stroke-width="16"/>
        </symbol>
        <symbol id="brand-badge" viewBox="0 0 128 64">
            <rect x="0" y="0" width="128" height="64" fill="#0a84ff"/>
            <circle cx="64" cy="32" r="20" fill="#ff3b30"/>
        </symbol>
    </svg>"##;

    let manifest = ingest_svg_asset(sprite, "custom_linoworx", "My Custom Icons").expect("ingest");
    assert_eq!(manifest.schema_version, 1);
    assert_eq!(manifest.pack_id, "custom_linoworx");
    assert_eq!(manifest.source_type, "symbol_sprite");
    assert_eq!(manifest.icons.len(), 2);

    // Icons are sorted deterministically by `id`: brand_badge then node_magnet.
    let logo = &manifest.icons[0];
    assert_eq!(logo.id, "custom_linoworx/brand_badge");
    assert_eq!(logo.kind, IconKind::Logo);
    assert!(!logo.tintable);
    assert_eq!(logo.viewbox, [0.0, 0.0, 24.0, 24.0]);
    assert!(logo.svg_content.contains("#0a84ff") && logo.svg_content.contains("#ff3b30"));
    assert!(
        logo.svg_content
            .contains("translate(0.00 6.00) scale(0.1875)"),
        "non-square 128x64 viewBox must center vertically inside 24x24: {}",
        logo.svg_content
    );

    let glyph = &manifest.icons[1];
    assert_eq!(glyph.id, "custom_linoworx/node_magnet");
    assert_eq!(glyph.kind, IconKind::Glyph);
    assert!(glyph.tintable);
    assert_eq!(glyph.viewbox, [0.0, 0.0, 24.0, 24.0]);
    assert!(glyph.svg_content.contains("stroke=\"currentColor\""));
    assert!(glyph.svg_content.contains("fill=\"none\""));
    assert!(
        glyph
            .svg_content
            .contains("translate(0.00 0.00) scale(0.09375)"),
        "256x256 viewBox must scale cleanly to 24x24: {}",
        glyph.svg_content
    );

    let json = serialize_manifest_json(&manifest).expect("manifest json");
    let expected_json = r#"{
  "display_name": "My Custom Icons",
  "icons": [
    {
      "id": "custom_linoworx/brand_badge",
      "kind": "logo",
      "name": "brand-badge",
      "svg_path": "packs/custom_linoworx/brand_badge.svg",
      "tags": [
        "badge",
        "brand"
      ],
      "tintable": false,
      "viewbox": [
        0,
        0,
        24,
        24
      ]
    },
    {
      "id": "custom_linoworx/node_magnet",
      "kind": "glyph",
      "name": "node-magnet",
      "svg_path": "packs/custom_linoworx/node_magnet.svg",
      "tags": [
        "magnet",
        "node"
      ],
      "tintable": true,
      "viewbox": [
        0,
        0,
        24,
        24
      ]
    }
  ],
  "pack_id": "custom_linoworx",
  "schema_version": 1,
  "source_type": "symbol_sprite"
}"#;
    assert_eq!(json, expected_json);

    // Single SVG with currentColor classifies as Glyph.
    let single = r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M5 12h14"/></svg>"##;
    let single_manifest = ingest_svg_asset(single, "ui", "Arrow Right").expect("single svg");
    assert_eq!(single_manifest.source_type, "single_svg");
    assert_eq!(single_manifest.icons[0].kind, IconKind::Glyph);
    assert!(single_manifest.icons[0].tintable);
    assert!(!single_manifest.icons[0].svg_content.contains("transform="));

    // Malformed XML returns SvgError.
    let bad = ingest_svg_asset("<not-svg></not-svg>", "ui", "Bad").expect_err("bad root");
    assert!(matches!(bad, EngineError::SvgError { .. }));
}
