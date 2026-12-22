package com.worx.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.IconAssetDto
import com.worx.contracts.ModeRegistry
import com.worx.contracts.StudioMode
import com.worx.ui.theme.LocalWorxTokens
import com.worx.ui.theme.WorxGlassSurface
import com.worx.ui.theme.WorxTokens
import dev.chrisbanes.haze.HazeState
import java.util.Locale

enum class CommandCategory(val label: String) {
    MODE("Mode"),
    TOOL("Tool"),
    ACTION("Action"),
    ICON("Icon"),
}

data class CommandItem(
    val id: String,
    val title: String,
    val category: CommandCategory,
    val shortcut: String? = null,
    val subtitle: String? = null,
    val keywords: List<String> = emptyList(),
)

/**
 * Generates the default searchable command list spanning modes, tools, core actions, and icons.
 */
fun buildDefaultCommands(icons: List<IconAssetDto> = emptyList()): List<CommandItem> {
    val items = mutableListOf<CommandItem>()

    StudioMode.entries.forEach { mode ->
        val spec = ModeRegistry[mode] ?: return@forEach
        items.add(
            CommandItem(
                id = "mode:${mode.name}",
                title = "Switch to ${spec.label} Mode",
                category = CommandCategory.MODE,
                shortcut = spec.shortcutKey.toString(),
                keywords = listOf(mode.name.lowercase(Locale.ROOT), spec.label.lowercase(Locale.ROOT)),
            ),
        )
    }

    val seenTools = mutableSetOf<String>()
    ModeRegistry.values.forEach { spec ->
        spec.tools.forEach { tool ->
            if (seenTools.add(tool.name)) {
                val label = toolDisplayName(tool)
                items.add(
                    CommandItem(
                        id = "tool:${tool.name}",
                        title = label,
                        category = CommandCategory.TOOL,
                        shortcut = toolShortcutChar(tool)?.toString(),
                        subtitle = spec.label,
                        keywords = listOf(tool.name.lowercase(Locale.ROOT), spec.label.lowercase(Locale.ROOT)),
                    ),
                )
            }
        }
    }

    items.addAll(
        listOf(
            CommandItem("action:undo", "Undo", CommandCategory.ACTION, "Ctrl+Z"),
            CommandItem("action:redo", "Redo", CommandCategory.ACTION, "Ctrl+Shift+Z"),
            CommandItem("action:group", "Group Selection", CommandCategory.ACTION, "Ctrl+G"),
            CommandItem("action:duplicate", "Duplicate Selection", CommandCategory.ACTION, "Ctrl+D"),
            CommandItem("action:save", "Save Project", CommandCategory.ACTION, "Ctrl+S"),
            CommandItem("action:export_bundle", "Export OpenCode Handoff Bundle", CommandCategory.ACTION, "Ctrl+E"),
            CommandItem("action:zen_canvas", "Toggle Zen Canvas", CommandCategory.ACTION, "Tab"),
            CommandItem("action:present_strip", "Present Storyboard Strip", CommandCategory.ACTION, "F5"),
            CommandItem("action:cycle_future", "Cycle Future Branch", CommandCategory.ACTION),
            CommandItem("action:toggle_bridge", "Toggle OpenCode Bridge Drawer", CommandCategory.ACTION),
            CommandItem("action:toggle_assets", "Toggle Asset Shelf", CommandCategory.ACTION),
        ),
    )

    icons.forEach { icon ->
        items.add(
            CommandItem(
                id = "icon:${icon.id}",
                title = icon.name,
                category = CommandCategory.ICON,
                subtitle = icon.kind,
                keywords = icon.tags,
            ),
        )
    }

    return items
}

/**
 * Pure JVM-testable deterministic search ranking for [CommandPalette].
 * Precedence: exact title > title prefix > word prefix > title substring > shortcut > keyword/subtitle/category.
 * Ties break deterministically by `title` (case-insensitive) then `id`.
 */
fun filterCommands(commands: List<CommandItem>, query: String): List<CommandItem> {
    val q = query.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) {
        return commands.sortedWith(
            compareBy<CommandItem> { it.category.ordinal }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id },
        )
    }

    return commands.mapNotNull { item ->
        val title = item.title.lowercase(Locale.ROOT)
        val shortcut = item.shortcut?.lowercase(Locale.ROOT).orEmpty()
        val subtitle = item.subtitle?.lowercase(Locale.ROOT).orEmpty()
        val category = item.category.label.lowercase(Locale.ROOT)
        val score = when {
            title == q -> 0
            title.startsWith(q) -> 1
            title.split(' ', '-', '_', '/').any { it.startsWith(q) } -> 2
            title.contains(q) -> 3
            shortcut == q || shortcut.contains(q) -> 4
            item.keywords.any { it.lowercase(Locale.ROOT).contains(q) } -> 5
            subtitle.contains(q) || category.contains(q) -> 6
            else -> return@mapNotNull null
        }
        score to item
    }.sortedWith(
        compareBy<Pair<Int, CommandItem>> { it.first }
            .thenBy { it.second.category.ordinal }
            .thenBy { it.second.title.lowercase(Locale.ROOT) }
            .thenBy { it.second.id },
    ).map { it.second }
}

/**
 * `Ctrl+K` / 3-finger swipe-up searchable command palette overlay across modes, tools, actions, and icons.
 */
@Composable
fun CommandPalette(
    visible: Boolean,
    commands: List<CommandItem>,
    onCommandSelected: (CommandItem) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    if (!visible) return
    val tokens = LocalWorxTokens.current
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val results = remember(commands, query) { filterCommands(commands, query) }

    LaunchedEffect(visible) {
        focusRequester.requestFocus()
    }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(top = 72.dp, start = 24.dp, end = 24.dp),
    ) {
        WorxGlassSurface(
            hazeState = hazeState,
            thermalHeadroom = thermalHeadroom,
            shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
            modifier = Modifier
                .widthIn(min = 320.dp, max = 560.dp)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Search header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = tokens.accentPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = "Search modes, tools, actions, or icons…",
                                color = tokens.contentMuted,
                                fontSize = 14.sp,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = tokens.contentPrimary, fontSize = 14.sp),
                            cursorBrush = SolidColor(tokens.accentPrimary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close command palette",
                        tint = tokens.contentMuted,
                        modifier = Modifier
                            .size(20.dp)
                            .clickable(onClick = onDismiss),
                    )
                }

                HorizontalDivider(color = tokens.hairlineDivider)

                if (results.isEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    ) {
                        Text(
                            text = "No commands match \"$query\"",
                            color = tokens.contentMuted,
                            fontSize = 13.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .padding(vertical = 6.dp, horizontal = 6.dp),
                    ) {
                        items(items = results, key = { it.id }) { item ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onCommandSelected(item)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(tokens.accentPrimary.copy(alpha = 0.14f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = item.category.label,
                                        color = tokens.accentPrimary,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = item.title,
                                    color = tokens.contentPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!item.subtitle.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = item.subtitle,
                                        color = tokens.contentMuted,
                                        fontSize = 11.sp,
                                    )
                                }
                                if (!item.shortcut.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(tokens.hairlineDivider)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = item.shortcut,
                                            color = tokens.contentSecondary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}
