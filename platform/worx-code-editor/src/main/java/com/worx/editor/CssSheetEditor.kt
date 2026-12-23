package com.worx.editor

import android.content.Context
import android.graphics.Typeface
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.worx.contracts.CssDiagnosticDto
import com.worx.contracts.CssDiagnosticSeverity
import com.worx.contracts.TokenBlastRadiusDto
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import java.lang.ref.WeakReference

/**
 * Controller handle decoupling symbol bars, scrubbers, and workspace mode switches from
 * `sora-editor` internals.
 */
class CssEditorHandle {
    private var editorRef: WeakReference<CodeEditor>? = null

    internal fun attach(editor: CodeEditor) {
        editorRef = WeakReference(editor)
    }

    internal fun detach(editor: CodeEditor) {
        if (editorRef?.get() === editor) {
            editorRef = null
        }
    }

    fun insertText(text: String, cursorOffset: Int = 0) {
        val editor = editorRef?.get() ?: return
        editor.insertText(text, text.length + cursorOffset)
    }

    fun moveCursor(delta: Int) {
        val editor = editorRef?.get() ?: return
        val cursor = editor.cursor
        val content = editor.text
        val currentIndex = content.getCharIndex(cursor.leftLine, cursor.leftColumn)
        val targetIndex = (currentIndex + delta).coerceIn(0, content.length)
        val pos = content.indexer.getCharPosition(targetIndex)
        editor.setSelection(pos.line, pos.column)
    }

    fun undo() {
        editorRef?.get()?.undo()
    }

    fun redo() {
        editorRef?.get()?.redo()
    }

    fun jumpToCssClass(cssClass: String) {
        val editor = editorRef?.get() ?: return
        val normalized = cssClass.trim().removePrefix(".")
        if (normalized.isEmpty()) return
        val targetLine = findSelectorLine(editor.text.toString(), normalized) ?: return
        val lineLength = editor.text.getColumnCount(targetLine)
        editor.setSelectionRegion(targetLine, 0, targetLine, lineLength)
        editor.ensureSelectionVisible()
    }
}

/**
 * Clamps editor pinch-to-zoom font size into `[minSp, maxSp]`.
 */
fun clampEditorFontSizeSp(
    sizeSp: Float,
    minSp: Float = DEFAULT_MIN_FONT_SIZE_SP,
    maxSp: Float = DEFAULT_MAX_FONT_SIZE_SP,
): Float {
    val safeMin = minOf(minSp, maxSp)
    val safeMax = maxOf(minSp, maxSp)
    val safeSize = if (sizeSp.isFinite()) sizeSp else DEFAULT_FONT_SIZE_SP
    return safeSize.coerceIn(safeMin, safeMax)
}

/**
 * Lightweight line scanner locating the 0-based line containing a `.className` selector header.
 * Used purely for UI jump-to-rule highlighting; `lightningcss` in Rust remains the sole CSS parser.
 */
internal fun findSelectorLine(text: String, cssClass: String): Int? {
    val target = ".${cssClass.trim().removePrefix(".")}"
    if (target == ".") return null
    val lines = text.lineSequence().iterator()
    var lineIndex = 0
    while (lines.hasNext()) {
        val trimmed = lines.next().trim()
        if (trimmed.startsWith(target)) {
            val nextIdx = target.length
            val boundaryOk = nextIdx == trimmed.length ||
                trimmed[nextIdx].isWhitespace() ||
                trimmed[nextIdx] == '{' ||
                trimmed[nextIdx] == ',' ||
                trimmed[nextIdx] == ':'
            if (boundaryOk) return lineIndex
        }
        lineIndex++
    }
    return null
}

/**
 * Lightweight backward line scan extracting the enclosing `.className` selector label at [lineIndex]
 * for bidirectional Code -> Canvas outline highlighting.
 */
internal fun findEnclosingCssClass(text: String, lineIndex: Int): String? {
    if (lineIndex < 0) return null
    val lines = text.lines()
    val start = lineIndex.coerceAtMost(lines.lastIndex)
    for (i in start downTo 0) {
        val trimmed = lines[i].trim()
        if (trimmed.startsWith(":root")) return null
        if (trimmed.startsWith(".") && trimmed.contains("{")) {
            val end = trimmed.indexOfFirst { it.isWhitespace() || it == '{' || it == ',' || it == ':' }
            if (end > 1) return trimmed.substring(0, end)
        }
        if (trimmed == "}" && i < start) return null
    }
    return null
}

private const val DEFAULT_FONT_SIZE_SP = 14f
private const val DEFAULT_MIN_FONT_SIZE_SP = 10f
private const val DEFAULT_MAX_FONT_SIZE_SP = 28f
private const val CSS_TEXTMATE_SCOPE = "source.css"
private const val CSS_TEXTMATE_GRAMMAR_ASSET = "textmate/css.tmLanguage.json"

private fun tryAttachTextMateCssLanguage(context: Context, editor: CodeEditor) {
    val hasBundle = runCatching {
        context.assets.open(CSS_TEXTMATE_GRAMMAR_ASSET).use { true }
    }.getOrDefault(false)
    if (!hasBundle) return

    runCatching {
        FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(context.assets))
        val registry = GrammarRegistry.getInstance()
        registry.loadGrammars("textmate/languages.json")
        if (registry.findGrammar(CSS_TEXTMATE_SCOPE) != null) {
            editor.setEditorLanguage(TextMateLanguage.create(CSS_TEXTMATE_SCOPE, true))
        }
    }
}

private fun applyDiagnostics(
    editor: CodeEditor,
    diagnostics: List<CssDiagnosticDto>,
) {
    if (diagnostics.isEmpty()) {
        editor.diagnostics = null
        return
    }
    val container = DiagnosticsContainer()
    val content = editor.text
    val maxLine = (content.lineCount - 1).coerceAtLeast(0)
    diagnostics.forEach { diag ->
        val safeLine = diag.line.coerceIn(0, maxLine)
        val lineLength = content.getColumnCount(safeLine)
        val startCol = (diag.column - 1).coerceIn(0, lineLength)
        val endCol = if (lineLength > startCol) lineLength else startCol
        val startIdx = content.getCharIndex(safeLine, startCol)
        val endIdx = content.getCharIndex(safeLine, endCol).coerceAtLeast(startIdx)
        val severity = when (diag.severity) {
            CssDiagnosticSeverity.ERROR -> DiagnosticRegion.SEVERITY_ERROR
            CssDiagnosticSeverity.WARNING -> DiagnosticRegion.SEVERITY_WARNING
        }
        container.addDiagnostic(
            DiagnosticRegion(
                startIdx,
                endIdx,
                severity,
                0L,
                DiagnosticDetail(diag.message),
            ),
        )
    }
    editor.diagnostics = container
}

/**
 * `sora-editor:0.23.5` Compose adapter for editing `spec.css` stylesheets on tablet & DeX.
 *
 * Features:
 * - Optional `language-textmate` CSS grammar wiring with clean fallback if assets are absent.
 * - Sticky lines showing the active selector header while scrolling long rulesets.
 * - Pinch-to-zoom font size clamped between [minFontSizeSp] and [maxFontSizeSp].
 * - Focus callback ([onFocusChanged]) so `DexShortcutRouter` yields single-key shortcuts while typing.
 * - Non-destructive diagnostic gutter & badge preserving the last valid canvas render.
 * - Bidirectional Canvas <-> CSS selector highlight ([selectedCssClass] / [onActiveCssClassChanged]).
 * - `:root` token blast-radius badge ([tokenBlastRadius]).
 */
@Composable
fun CssSheetEditor(
    text: String,
    onTextChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
    handle: CssEditorHandle = remember { CssEditorHandle() },
    diagnostics: List<CssDiagnosticDto> = emptyList(),
    selectedCssClass: String? = null,
    onActiveCssClassChanged: (String?) -> Unit = {},
    tokenBlastRadius: TokenBlastRadiusDto? = null,
    onFocusChanged: (Boolean) -> Unit = {},
    stickyLinesEnabled: Boolean = true,
    wordWrap: Boolean = true,
    initialFontSizeSp: Float = DEFAULT_FONT_SIZE_SP,
    minFontSizeSp: Float = DEFAULT_MIN_FONT_SIZE_SP,
    maxFontSizeSp: Float = DEFAULT_MAX_FONT_SIZE_SP,
) {
    var editorInstance by remember { mutableStateOf<CodeEditor?>(null) }
    var lastEmittedText by remember { mutableStateOf(text) }
    var activeSelector by remember { mutableStateOf<String?>(selectedCssClass) }

    Column(modifier = modifier.fillMaxSize()) {
        // Context strip only appears when there is something to say about the caret/token —
        // it must not squat above the sheet on every mount in compact docks.
        if (activeSelector != null || tokenBlastRadius != null) {
            EditorContextStrip(
                activeSelector = activeSelector,
                tokenBlastRadius = tokenBlastRadius,
                diagnosticCount = diagnostics.size,
                hasErrors = diagnostics.any { it.severity == CssDiagnosticSeverity.ERROR },
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    CodeEditor(context).apply {
                        // Studio chrome is dark-first; without this the editor mounts in sora's
                        // light default scheme (blinding white sheet + white symbol margins).
                        colorScheme = SchemeDarcula()
                        typefaceText = Typeface.MONOSPACE
                        typefaceLineNumber = Typeface.MONOSPACE
                        setTextSize(clampEditorFontSizeSp(initialFontSizeSp, minFontSizeSp, maxFontSizeSp))
                        isScalable = true
                        isWordwrap = wordWrap
                        props.stickyScroll = stickyLinesEnabled
                        setText(text)
                        tryAttachTextMateCssLanguage(context, this)

                        setOnFocusChangeListener { _, hasFocus ->
                            onFocusChanged(hasFocus)
                        }

                        subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                            val updated = this.text.toString()
                            if (updated != lastEmittedText) {
                                lastEmittedText = updated
                                onTextChanged(updated)
                            }
                        }

                        subscribeEvent(SelectionChangeEvent::class.java) { event, _ ->
                            val clamped = clampEditorFontSizeSp(textSizePx / resources.displayMetrics.scaledDensity, minFontSizeSp, maxFontSizeSp)
                            if (kotlin.math.abs(clamped - textSizePx / resources.displayMetrics.scaledDensity) > 0.25f) {
                                setTextSize(clamped)
                            }
                            val found = findEnclosingCssClass(this.text.toString(), event.left.line)
                            if (found != activeSelector) {
                                activeSelector = found
                                onActiveCssClassChanged(found)
                            }
                        }

                        handle.attach(this)
                        editorInstance = this
                    }
                },
                update = { editor ->
                    editor.isWordwrap = wordWrap
                    editor.props.stickyScroll = stickyLinesEnabled
                    if (text != lastEmittedText && text != editor.text.toString()) {
                        lastEmittedText = text
                        editor.setText(text)
                    }
                    applyDiagnostics(editor, diagnostics)
                },
            )
        }

        if (diagnostics.isNotEmpty()) {
            val top = diagnostics.first()
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = if (top.severity == CssDiagnosticSeverity.ERROR) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.tertiaryContainer
                },
            ) {
                Text(
                    text = "L${top.line + 1}:${top.column} · ${top.message}" +
                        if (diagnostics.size > 1) " (+${diagnostics.size - 1} more)" else "",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (top.severity == CssDiagnosticSeverity.ERROR) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    },
                )
            }
        }
    }

    LaunchedEffect(selectedCssClass) {
        if (!selectedCssClass.isNullOrBlank()) {
            activeSelector = if (selectedCssClass.startsWith(".")) selectedCssClass else ".$selectedCssClass"
            handle.jumpToCssClass(selectedCssClass)
        }
    }

    DisposableEffect(editorInstance) {
        onDispose {
            editorInstance?.let { editor ->
                handle.detach(editor)
                editor.release()
            }
        }
    }
}

@Composable
private fun EditorContextStrip(
    activeSelector: String?,
    tokenBlastRadius: TokenBlastRadiusDto?,
    diagnosticCount: Int,
    hasErrors: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!activeSelector.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = activeSelector,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (tokenBlastRadius != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = "${tokenBlastRadius.tokenName} · ${tokenBlastRadius.nodeIds.size} nodes · ${tokenBlastRadius.frameCount} frames",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (diagnosticCount > 0) {
                Text(
                    text = "$diagnosticCount ${if (hasErrors) "err" else "warn"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasErrors) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
                )
            }
        }
    }
}
