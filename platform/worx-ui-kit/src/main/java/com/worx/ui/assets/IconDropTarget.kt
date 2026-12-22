package com.worx.ui.assets

import android.app.Activity
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.DragEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalContext

/**
 * Supported MIME types accepted by the Asset Shelf drop zone.
 */
val SUPPORTED_ICON_MIME_TYPES: Set<String> = setOf(
    "image/svg+xml",
    "image/png",
    "application/octet-stream",
    ClipDescription.MIMETYPE_TEXT_URILIST,
)

/**
 * Payload emitted when one or more icon/sprite files are dropped onto the Asset Shelf.
 */
data class DroppedAssetBatch(
    val uris: List<Uri>,
    val mimeTypes: List<String>,
)

/**
 * Pure helper checking whether any MIME type in a drag event can represent an SVG/PNG asset.
 */
fun acceptsIconDropMimeTypes(mimeTypes: Collection<String>): Boolean =
    mimeTypes.any { mime ->
        mime in SUPPORTED_ICON_MIME_TYPES ||
            mime.startsWith("image/")
    }

/**
 * Finds the hosting [Activity] from a Compose [Context] for `requestDragAndDropPermissions()`.
 */
tailrec fun Context.findHostingActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostingActivity()
    else -> null
}

/**
 * Lifecycle-safe wrapper ensuring `DragAndDropPermissions.release()` is always called
 * after reading dropped `ClipData` URIs.
 */
inline fun <R> withDragAndDropPermissions(
    activity: Activity?,
    dragEvent: DragEvent,
    block: () -> R,
): R {
    val permissions = activity?.requestDragAndDropPermissions(dragEvent)
    return try {
        block()
    } finally {
        permissions?.release()
    }
}

/**
 * Attaches a cross-app `Modifier.dragAndDropTarget` that safely acquires/releases
 * `requestDragAndDropPermissions()` and extracts dropped `.svg` / `.png` URIs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.iconDropTarget(
    onHoverChanged: (Boolean) -> Unit = {},
    onAssetsDropped: (DroppedAssetBatch) -> Unit,
): Modifier {
    val activity = LocalContext.current.findHostingActivity()
    val callback = remember(activity, onHoverChanged, onAssetsDropped) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) {
                onHoverChanged(true)
            }

            override fun onExited(event: DragAndDropEvent) {
                onHoverChanged(false)
            }

            override fun onEnded(event: DragAndDropEvent) {
                onHoverChanged(false)
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                onHoverChanged(false)
                val androidEvent = event.toAndroidDragEvent()
                val clipData = androidEvent.clipData ?: return false
                val mimeList = event.mimeTypes().toList()
                val uris = mutableListOf<Uri>()
                withDragAndDropPermissions(activity, androidEvent) {
                    for (i in 0 until clipData.itemCount) {
                        val uri = clipData.getItemAt(i).uri
                        if (uri != null) {
                            uris.add(uri)
                        }
                    }
                }
                if (uris.isEmpty()) return false
                onAssetsDropped(DroppedAssetBatch(uris = uris, mimeTypes = mimeList))
                return true
            }
        }
    }

    return dragAndDropTarget(
        shouldStartDragAndDrop = { event -> acceptsIconDropMimeTypes(event.mimeTypes()) },
        target = callback,
    )
}
