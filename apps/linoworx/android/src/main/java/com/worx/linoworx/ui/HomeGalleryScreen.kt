package com.worx.linoworx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.linoworx.state.ProjectSummary
import com.worx.ui.theme.LocalWorxTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A quick-start canvas preset shown on the Home screen. */
data class GalleryTemplate(
    val label: String,
    val detail: String,
    val widthPx: Int,
    val heightPx: Int,
    val playground: Boolean = false,
)

private val GALLERY_TEMPLATES = listOf(
    GalleryTemplate("Tab S10 FE+", "1280 × 800", 1280, 800),
    GalleryTemplate("Phone", "390 × 844", 390, 844),
    GalleryTemplate("Desktop", "1440 × 900", 1440, 900),
    GalleryTemplate("Icon Grid", "240 × 240 · 24px cells", 240, 240),
)

/**
 * Launch destination: project gallery with template quick-starts, `.worx` import, and the recent
 * documents grid. Studio chrome stays hidden until a project is opened or created.
 */
@Composable
fun HomeGalleryScreen(
    recentProjects: List<ProjectSummary>,
    onNewProject: (widthPx: Int, heightPx: Int) -> Unit,
    onImportWorx: () -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenPlayground: () -> Unit,
    onDeleteProject: (String) -> Unit,
    onDuplicateProject: (String) -> Unit,
    onRenameProject: (String, String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWorxTokens.current
    var pendingDelete by remember { mutableStateOf<ProjectSummary?>(null) }
    var renaming by remember { mutableStateOf<ProjectSummary?>(null) }

    LaunchedEffect(Unit) { onRefresh() }

    Scaffold(
        containerColor = tokens.surfaceCanvas,
        modifier = modifier,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(horizontal = 28.dp),
        ) {
            Spacer(modifier = Modifier.height(28.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "LinoWorx",
                        color = tokens.contentPrimary,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Vector · Layout · Audit studio for the stylus",
                        color = tokens.contentMuted,
                        fontSize = 13.sp,
                    )
                }
                OutlinedButton(onClick = onImportWorx) {
                    Text("Import .worx")
                }
                Spacer(Modifier.width(10.dp))
                Button(onClick = { onNewProject(1280, 800) }) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Project")
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = "Quick start",
                color = tokens.contentSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(GALLERY_TEMPLATES) { template ->
                    TemplateCard(template = template, onClick = { onNewProject(template.widthPx, template.heightPx) })
                }
                item {
                    TemplateCard(
                        template = GalleryTemplate(
                            label = "Interactive Playground",
                            detail = "Guided stylus quest",
                            widthPx = 0,
                            heightPx = 0,
                            playground = true,
                        ),
                        onClick = onOpenPlayground,
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Recent projects",
                color = tokens.contentSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(10.dp))
            if (recentProjects.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(bottom = 40.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No saved projects yet", color = tokens.contentMuted, fontSize = 14.sp)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Create one from a template above, or import an existing .worx file.",
                            color = tokens.contentMuted,
                            fontSize = 12.sp,
                        )
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 210.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(recentProjects, key = { it.path }) { project ->
                        ProjectCard(
                            project = project,
                            onOpen = { onOpenProject(project.path) },
                            onRename = { renaming = project },
                            onDuplicate = { onDuplicateProject(project.path) },
                            onDelete = { pendingDelete = project },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { project ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete \"${project.name}\"?") },
            text = { Text("The saved .worx file and its recovery copy are removed from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteProject(project.path)
                    },
                ) { Text("Delete", color = tokens.statusError) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }

    renaming?.let { project ->
        RenameDialog(
            project = project,
            onDismiss = { renaming = null },
            onConfirm = { newName ->
                renaming = null
                onRenameProject(project.path, newName)
            },
        )
    }
}

@Composable
private fun TemplateCard(template: GalleryTemplate, onClick: () -> Unit) {
    val tokens = LocalWorxTokens.current
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = tokens.surfaceElevated),
        modifier = Modifier.width(210.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(16.dp),
        ) {
            // Proportional mini-artboard glyph previews the canvas the template will spawn.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF191C20)),
            ) {
                if (template.playground) {
                    Text("★", color = tokens.statusWarning, fontSize = 18.sp)
                } else {
                    val aspect = if (template.widthPx >= template.heightPx) 1f else template.widthPx / template.heightPx.toFloat()
                    Box(
                        modifier = Modifier
                            .width((26 * aspect).dp.coerceAtLeast(10.dp))
                            .height(26.dp)
                            .background(tokens.accentPrimary.copy(alpha = 0.75f), RoundedCornerShape(3.dp)),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = template.label,
                    color = tokens.contentPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(template.detail, color = tokens.contentMuted, fontSize = 11.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectCard(
    project: ProjectSummary,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = LocalWorxTokens.current
    var menuOpen by remember { mutableStateOf(false) }
    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = tokens.surfaceElevated),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF191C20)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(30.dp)
                        .background(tokens.contentSecondary.copy(alpha = 0.35f), RoundedCornerShape(3.dp)),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = project.name,
                    color = tokens.contentPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Project options",
                        tint = tokens.contentSecondary,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable(onClick = { menuOpen = true }),
                    )
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Open") },
                            onClick = {
                                menuOpen = false
                                onOpen()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            onClick = {
                                menuOpen = false
                                onRename()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            onClick = {
                                menuOpen = false
                                onDuplicate()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = tokens.statusError) },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
            Text(
                text = "${formatRelativeTime(project.lastModifiedMs)} · ${formatSize(project.sizeBytes)}",
                color = tokens.contentMuted,
                fontSize = 11.sp,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenameDialog(project: ProjectSummary, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(project.name) }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Card(shape = RoundedCornerShape(18.dp)) {
            Column(modifier = Modifier.padding(18.dp).width(320.dp)) {
                Text("Rename project", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(6.dp))
                    Button(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text("Rename") }
                }
            }
        }
    }
}

private fun formatRelativeTime(timestampMs: Long): String {
    val deltaMs = System.currentTimeMillis() - timestampMs
    val minutes = deltaMs / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        deltaMs < 0L || minutes < 1L -> "just now"
        minutes < 60L -> "${minutes}m ago"
        hours < 24L -> "${hours}h ago"
        days < 7L -> "${days}d ago"
        else -> SimpleDateFormat("dd MMM yyyy", Locale.ROOT).format(Date(timestampMs))
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576f)
    bytes >= 1_024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1_024f)
    else -> "$bytes B"
}
