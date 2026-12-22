package com.worx.editor

import com.worx.contracts.CssApplyResultDto
import com.worx.contracts.CssDiagnosticDto
import com.worx.contracts.CssDiagnosticSeverity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CodeEditorTest {

    @Test
    fun debounceControllerUses120msNormalDelay() = runTest {
        val applied = mutableListOf<String>()
        val controller = CssDebounceController(
            scope = this,
            initialText = ".box { padding: 8px; }",
            onApply = { css ->
                applied += css
                CssApplyResultDto(accepted = true, revision = applied.size.toLong(), diagnostics = emptyList())
            },
        )

        controller.onTextChanged(".box { padding: 12px; }")
        assertEquals(".box { padding: 12px; }", controller.pendingText)

        advanceTimeBy(119L)
        runCurrent()
        assertTrue("Should not apply before 120 ms", applied.isEmpty())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(".box { padding: 12px; }"), applied)
        assertNull(controller.pendingText)
        assertEquals(".box { padding: 12px; }", controller.lastValidText)
    }

    @Test
    fun debounceControllerWidensTo220msWhenThermalHeadroomHigh() = runTest {
        val applied = mutableListOf<String>()
        val controller = CssDebounceController(
            scope = this,
            initialText = ".card { gap: 4px; }",
            onApply = { css ->
                applied += css
                CssApplyResultDto(accepted = true, revision = 2L, diagnostics = emptyList())
            },
        )

        controller.updateThermalHeadroom(0.90f)
        assertEquals(220L, controller.currentDebounceDelayMs())

        controller.onTextChanged(".card { gap: 16px; }")
        advanceTimeBy(120L)
        runCurrent()
        assertTrue("Should remain debounced at 120 ms under thermal throttle", applied.isEmpty())

        advanceTimeBy(99L)
        runCurrent()
        assertTrue("Should remain debounced at 219 ms under thermal throttle", applied.isEmpty())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(".card { gap: 16px; }"), applied)
    }

    @Test
    fun debounceControllerFlushNowCommitsImmediately() = runTest {
        val applied = mutableListOf<String>()
        val controller = CssDebounceController(
            scope = this,
            initialText = ".btn { border-radius: 4px; }",
            onApply = { css ->
                applied += css
                CssApplyResultDto(accepted = true, revision = 3L, diagnostics = emptyList())
            },
        )

        controller.onTextChanged(".btn { border-radius: 12px; }")
        val result = controller.flushNow()
        assertEquals(true, result?.accepted)
        assertEquals(listOf(".btn { border-radius: 12px; }"), applied)
        assertNull(controller.pendingText)
        assertEquals(".btn { border-radius: 12px; }", controller.lastValidText)

        // Ensure no duplicate apply fires when virtual time passes
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(1, applied.size)
    }

    @Test
    fun debounceControllerPreservesLastValidTextOnError() = runTest {
        val initial = ".panel { padding: 16px; }"
        val diagnostic = CssDiagnosticDto(
            line = 0,
            column = 18,
            message = "Unexpected EOF",
            severity = CssDiagnosticSeverity.ERROR,
        )
        val controller = CssDebounceController(
            scope = this,
            initialText = initial,
            onApply = {
                CssApplyResultDto(
                    accepted = false,
                    revision = 1L,
                    diagnostics = listOf(diagnostic),
                )
            },
        )

        controller.onTextChanged(".panel { padding: 16")
        advanceTimeBy(120L)
        runCurrent()

        assertEquals(initial, controller.lastValidText)
        assertEquals(listOf(diagnostic), controller.diagnostics)
        assertNull(controller.pendingText)
    }

    @Test
    fun expandSnippetHandlesTokAndFx() {
        val tok = expandSnippet("tok")
        assertTrue(tok != null && tok.startsWith("--") && tok.endsWith(";"))

        val fx = expandSnippet("fx")
        assertEquals("display: flex; flex-direction: row; gap: var(--space-md);", fx)

        assertNull(expandSnippet("unknown"))
    }

    @Test
    fun adjustNumericSpanClampsAndPreservesUnits() {
        val source = "padding: 12px;"
        val start = source.indexOf("12px")
        val end = start + "12px".length

        assertEquals(
            "padding: 16px;",
            adjustNumericSpan(source, start, end, delta = 4f, min = 0f, max = 64f),
        )
        assertEquals(
            "padding: 64px;",
            adjustNumericSpan(source, start, end, delta = 100f, min = 0f, max = 64f),
        )
        assertEquals(
            "padding: 0px;",
            adjustNumericSpan(source, start, end, delta = -50f, min = 0f, max = 64f),
        )
    }

    @Test
    fun adjustNumericSpanHandlesDecimalsAndInvalidRanges() {
        val source = "opacity: 0.5;"
        val start = source.indexOf("0.5")
        val end = start + "0.5".length

        assertEquals(
            "opacity: 0.75;",
            adjustNumericSpan(source, start, end, delta = 0.25f, min = 0f, max = 1f),
        )
        assertEquals(source, adjustNumericSpan(source, -1, 5, 1f, 0f, 10f))
        assertEquals(source, adjustNumericSpan(source, 5, 5, 1f, 0f, 10f))
    }

    @Test
    fun formatAlphaSpanAndHexColorClampProperly() {
        assertEquals("0", formatAlphaSpan(-0.2f))
        assertEquals("0.75", formatAlphaSpan(0.75f))
        assertEquals("1", formatAlphaSpan(1.4f))

        assertEquals("#FF8000", formatHexColor(255, 128, 0))
        assertEquals("#00FF0080", formatHexColor(-10, 300, 0, 128))
    }

    @Test
    fun selectorLineHelpersFindExpectedClass() {
        val css = """
            :root {
              --accent: #3B82F6;
            }
            .card-primary {
              padding: 16px;
            }
        """.trimIndent()

        assertEquals(3, findSelectorLine(css, "card-primary"))
        assertEquals(".card-primary", findEnclosingCssClass(css, 4))
        assertNull(findEnclosingCssClass(css, 1))
    }

    @Test
    fun fontSizeClampEnforcesBounds() {
        assertEquals(10f, clampEditorFontSizeSp(6f, 10f, 28f))
        assertEquals(28f, clampEditorFontSizeSp(42f, 10f, 28f))
        assertEquals(18f, clampEditorFontSizeSp(18f, 10f, 28f))
    }
}
