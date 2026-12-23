package com.worx.ui.scaffold

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowHeightSizeClass
import androidx.window.core.layout.WindowWidthSizeClass
import com.worx.contracts.Handedness
import com.worx.contracts.StudioMode
import com.worx.ui.motion.WorxMotion
import com.worx.ui.theme.LocalWorxTokens
import com.worx.ui.theme.WorxGlassSurface
import com.worx.ui.theme.WorxTokens
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze

/**
 * Placement of the CSS editor dock responding to both height and width WindowSizeClass.
 */
enum class CssDockPlacement {
    HIDDEN,
    BOTTOM,
    SIDE_RAIL,
}

/**
 * Layout strategy for the right-hand inspector/layers region.
 */
enum class RightDrawerLayout {
    HIDDEN,
    SINGLE_TABBED,
    DUAL_RAIL_PINNED,
}

/**
 * Pure JVM-testable dock placement resolver.
 * Automatically swings the CSS editor dock to [CssDockPlacement.SIDE_RAIL] when window height is
 * compact (e.g., split-screen below Chrome/OpenCode) so the editor never squashes to two lines.
 */
fun resolveCssDockPlacement(
    isHeightCompact: Boolean,
    isCssDockExpanded: Boolean,
    mode: StudioMode,
    zenMode: Boolean = false,
): CssDockPlacement {
    if (zenMode) return CssDockPlacement.HIDDEN
    val shouldShow = isCssDockExpanded || mode == StudioMode.CODE
    if (!shouldShow) return CssDockPlacement.HIDDEN
    return if (isHeightCompact) CssDockPlacement.SIDE_RAIL else CssDockPlacement.BOTTOM
}

/**
 * Pure JVM-testable drawer layout resolver supporting dual-rail pinned Layers+Inspector when wide/DeX.
 */
fun resolveRightDrawerLayout(
    isWidthExpanded: Boolean,
    isDrawerOpen: Boolean,
    dualRailPinnedRequested: Boolean,
    zenMode: Boolean = false,
): RightDrawerLayout {
    if (zenMode || !isDrawerOpen) return RightDrawerLayout.HIDDEN
    return if (isWidthExpanded && dualRailPinnedRequested) {
        RightDrawerLayout.DUAL_RAIL_PINNED
    } else {
        RightDrawerLayout.SINGLE_TABBED
    }
}

/**
 * 13.1" 16:10 floating glass workspace scaffold reading both width and height [WindowSizeClass].
 *
 * - Floats slim glass pills over a full-bleed canvas marked with [Modifier.haze].
 * - Swings the CSS editor dock from the bottom slot to a side rail when height is COMPACT.
 * - Supports Zen Canvas chrome hide/show and dual-rail pinned Layers+Inspector when wide/DeX.
 * - Mirrors the floating toolbar and modifier puck edges according to [handedness].
 */
@Composable
fun StudioScaffold(
    activeMode: StudioMode,
    hazeState: HazeState,
    handedness: Handedness = Handedness.RIGHT,
    thermalHeadroom: Float = 0f,
    isZenMode: Boolean = false,
    isRightDrawerOpen: Boolean = true,
    dualRailPinned: Boolean = false,
    isCssDockExpanded: Boolean = false,
    isBridgeDrawerOpen: Boolean = false,
    modifier: Modifier = Modifier,
    topBar: (@Composable () -> Unit)? = null,
    topBarTrailing: (@Composable () -> Unit)? = null,
    modeSwitcher: (@Composable () -> Unit)? = null,
    breadcrumb: (@Composable () -> Unit)? = null,
    floatingToolbar: (@Composable () -> Unit)? = null,
    rightDrawerContent: (@Composable () -> Unit)? = null,
    layersRailContent: (@Composable () -> Unit)? = null,
    inspectorRailContent: (@Composable () -> Unit)? = null,
    cssEditorContent: (@Composable (placement: CssDockPlacement) -> Unit)? = null,
    bridgeDrawerContent: (@Composable () -> Unit)? = null,
    modifierPuck: (@Composable () -> Unit)? = null,
    overlays: (@Composable BoxScope.() -> Unit)? = null,
    canvasContent: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalWorxTokens.current
    val context = LocalContext.current
    val reducedMotion = WorxMotion.isReducedMotion(WorxMotion.readAnimatorDurationScale(context))
    val windowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
    val isWidthExpanded = windowSizeClass.windowWidthSizeClass == WindowWidthSizeClass.EXPANDED
    val isHeightCompact = windowSizeClass.windowHeightSizeClass == WindowHeightSizeClass.COMPACT

    val cssDockPlacement = resolveCssDockPlacement(
        isHeightCompact = isHeightCompact,
        isCssDockExpanded = isCssDockExpanded,
        mode = activeMode,
        zenMode = isZenMode,
    )
    val rightDrawerLayout = resolveRightDrawerLayout(
        isWidthExpanded = isWidthExpanded,
        isDrawerOpen = isRightDrawerOpen,
        dualRailPinnedRequested = dualRailPinned,
        zenMode = isZenMode,
    )

    // Toolbar sits on the opposite edge from the writing hand to reduce accidental palm taps.
    val toolbarOnStart = handedness == Handedness.RIGHT
    val toolbarAlignment = if (toolbarOnStart) Alignment.CenterStart else Alignment.CenterEnd
    val rightDrawerAlignment = if (toolbarOnStart) Alignment.CenterEnd else Alignment.CenterStart
    val cssSideRailAlignment = if (toolbarOnStart) Alignment.CenterEnd else Alignment.CenterStart

    val structSpecIntOffset = WorxMotion.specOrSnap<androidx.compose.ui.unit.IntOffset>(
        reducedMotion = reducedMotion,
        spec = WorxMotion.structural(),
    )
    val fadeSpec = WorxMotion.specOrSnap<Float>(
        reducedMotion = reducedMotion,
        spec = WorxMotion.quietFade(),
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas),
    ) {
        // Full-bleed canvas source for Haze backdrop blur.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .haze(state = hazeState),
            content = canvasContent,
        )

        // Top floating bar + ModeSwitcher (kept below the Android status bar / display cutout).
        AnimatedVisibility(
            visible = !isZenMode && (topBar != null || modeSwitcher != null || topBarTrailing != null),
            enter = fadeIn(fadeSpec) + slideInVertically(structSpecIntOffset) { -it / 2 },
            exit = fadeOut(fadeSpec) + slideOutVertically(structSpecIntOffset) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            // Three non-overlapping zones: leading actions left, mode pill centered,
            // trailing panels right. Each side claims at most half the free width.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .horizontalScroll(rememberScrollState()),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    topBar?.invoke()
                }
                Box(modifier = Modifier.wrapContentWidth()) {
                    modeSwitcher?.invoke()
                }
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .horizontalScroll(rememberScrollState()),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    topBarTrailing?.invoke()
                }
            }
        }

        // Isolation Mode breadcrumb chip beneath top bar
        AnimatedVisibility(
            visible = !isZenMode && breadcrumb != null,
            enter = fadeIn(fadeSpec),
            exit = fadeOut(fadeSpec),
            modifier = Modifier
                .align(if (toolbarOnStart) Alignment.TopStart else Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = 64.dp, start = 80.dp, end = 80.dp),
        ) {
            breadcrumb?.invoke()
        }

        // Thumb-side rail: floating toolbar and modifier puck share one stacked column so they
        // can never overlap each other, whatever the window height class.
        AnimatedVisibility(
            visible = !isZenMode && (floatingToolbar != null || modifierPuck != null),
            enter = fadeIn(fadeSpec) + slideInHorizontally(structSpecIntOffset) {
                if (toolbarOnStart) -it else it
            },
            exit = fadeOut(fadeSpec) + slideOutHorizontally(structSpecIntOffset) {
                if (toolbarOnStart) -it else it
            },
            modifier = Modifier
                .align(toolbarAlignment)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 24.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                floatingToolbar?.invoke()
                modifierPuck?.invoke()
            }
        }

        // Right-hand drawer(s): single tabbed OR dual-rail pinned Layers + Inspector (wide/DeX)
        AnimatedVisibility(
            visible = rightDrawerLayout != RightDrawerLayout.HIDDEN &&
                (rightDrawerContent != null || layersRailContent != null || inspectorRailContent != null),
            enter = fadeIn(fadeSpec) + slideInHorizontally(structSpecIntOffset) {
                if (toolbarOnStart) it else -it
            },
            exit = fadeOut(fadeSpec) + slideOutHorizontally(structSpecIntOffset) {
                if (toolbarOnStart) it else -it
            },
            modifier = Modifier
                .align(rightDrawerAlignment)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(
                    top = 64.dp,
                    bottom = if (cssDockPlacement == CssDockPlacement.BOTTOM) 224.dp else 16.dp,
                    start = 12.dp,
                    end = 12.dp,
                ),
        ) {
            when (rightDrawerLayout) {
                RightDrawerLayout.DUAL_RAIL_PINNED -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        if (layersRailContent != null) {
                            WorxGlassSurface(
                                hazeState = hazeState,
                                thermalHeadroom = thermalHeadroom,
                                shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                                modifier = Modifier
                                    .width(220.dp)
                                    .fillMaxHeight(),
                            ) {
                                layersRailContent()
                            }
                        }
                        if (inspectorRailContent != null) {
                            WorxGlassSurface(
                                hazeState = hazeState,
                                thermalHeadroom = thermalHeadroom,
                                shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                                modifier = Modifier
                                    .width(260.dp)
                                    .fillMaxHeight(),
                            ) {
                                inspectorRailContent()
                            }
                        } else if (rightDrawerContent != null) {
                            WorxGlassSurface(
                                hazeState = hazeState,
                                thermalHeadroom = thermalHeadroom,
                                shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                                modifier = Modifier
                                    .width(280.dp)
                                    .fillMaxHeight(),
                            ) {
                                rightDrawerContent()
                            }
                        }
                    }
                }

                RightDrawerLayout.SINGLE_TABBED -> {
                    if (rightDrawerContent != null) {
                        WorxGlassSurface(
                            hazeState = hazeState,
                            thermalHeadroom = thermalHeadroom,
                            shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                            modifier = Modifier
                                .width(280.dp)
                                .fillMaxHeight(),
                        ) {
                            rightDrawerContent()
                        }
                    }
                }

                RightDrawerLayout.HIDDEN -> Unit
            }
        }

        // CSS Editor dock: bottom slot normally, automatically swings to side rail on COMPACT height
        AnimatedVisibility(
            visible = cssDockPlacement == CssDockPlacement.BOTTOM && cssEditorContent != null,
            enter = fadeIn(fadeSpec) + slideInVertically(structSpecIntOffset) { it },
            exit = fadeOut(fadeSpec) + slideOutVertically(structSpecIntOffset) { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            WorxGlassSurface(
                hazeState = hazeState,
                thermalHeadroom = thermalHeadroom,
                shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 204.dp),
            ) {
                cssEditorContent?.invoke(CssDockPlacement.BOTTOM)
            }
        }

        AnimatedVisibility(
            visible = cssDockPlacement == CssDockPlacement.SIDE_RAIL && cssEditorContent != null,
            enter = fadeIn(fadeSpec) + slideInHorizontally(structSpecIntOffset) {
                if (toolbarOnStart) it else -it
            },
            exit = fadeOut(fadeSpec) + slideOutHorizontally(structSpecIntOffset) {
                if (toolbarOnStart) it else -it
            },
            modifier = Modifier
                .align(cssSideRailAlignment)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Horizontal))
                .padding(
                    top = 56.dp,
                    bottom = 12.dp,
                    start = if (rightDrawerLayout != RightDrawerLayout.HIDDEN && !toolbarOnStart) 304.dp else 12.dp,
                    end = if (rightDrawerLayout != RightDrawerLayout.HIDDEN && toolbarOnStart) 304.dp else 12.dp,
                ),
        ) {
            WorxGlassSurface(
                hazeState = hazeState,
                thermalHeadroom = thermalHeadroom,
                shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                modifier = Modifier
                    .widthIn(min = 280.dp, max = 380.dp)
                    .fillMaxHeight(),
            ) {
                cssEditorContent?.invoke(CssDockPlacement.SIDE_RAIL)
            }
        }

        // OpenCode Bridge floating drawer slot
        AnimatedVisibility(
            visible = !isZenMode && isBridgeDrawerOpen && bridgeDrawerContent != null,
            enter = fadeIn(fadeSpec) + slideInVertically(structSpecIntOffset) { -it / 2 },
            exit = fadeOut(fadeSpec) + slideOutVertically(structSpecIntOffset) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = 64.dp, end = 12.dp),
        ) {
            WorxGlassSurface(
                hazeState = hazeState,
                thermalHeadroom = thermalHeadroom,
                shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                modifier = Modifier.widthIn(min = 280.dp, max = 360.dp),
            ) {
                bridgeDrawerContent?.invoke()
            }
        }

        // Overlays (CommandPalette, PresentStrip, CanvasMinimap, toasts)
        overlays?.invoke(this)
    }
}
