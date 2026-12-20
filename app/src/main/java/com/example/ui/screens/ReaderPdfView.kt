package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.example.data.ReaderTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ReaderPdfView(
    pdfFile: File,
    pageIndex: Int,
    pageCount: Int,
    theme: ReaderTheme,
    onPageChange: (Int) -> Unit,
    onTapCenter: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pageBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var rendering by remember { mutableStateOf(true) }
    var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(pageIndex) { mutableStateOf(Offset.Zero) }

    val rendererHolder = remember(pdfFile.absolutePath) {
        runCatching {
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd to PdfRenderer(pfd)
        }.getOrNull()
    }

    DisposableEffect(rendererHolder) {
        onDispose {
            runCatching { rendererHolder?.second?.close() }
            runCatching { rendererHolder?.first?.close() }
        }
    }

    LaunchedEffect(rendererHolder, pageIndex) {
        val renderer = rendererHolder?.second ?: return@LaunchedEffect
        rendering = true
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                val safeIdx = pageIndex.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
                renderer.openPage(safeIdx).use { page ->
                    val targetWidth = 1440
                    val targetHeight = (targetWidth * (page.height.toFloat() / page.width.coerceAtLeast(1)))
                        .toInt()
                        .coerceIn(400, 2600)
                    val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(AndroidColor.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp.asImageBitmap()
                }
            }.getOrNull()
        }
        pageBitmap = rendered
        rendering = false
    }

    val colorFilter = remember(theme) {
        when (theme) {
            ReaderTheme.PAPER -> null
            ReaderTheme.SEPIA -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        0.95f, 0f, 0f, 0f, 0f,
                        0f, 0.90f, 0f, 0f, 0f,
                        0f, 0f, 0.78f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            ReaderTheme.NIGHT -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        -0.86f, 0f, 0f, 0f, 232f,
                        0f, -0.84f, 0f, 0f, 224f,
                        0f, 0f, -0.80f, 0f, 210f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            ReaderTheme.OLED -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        -0.85f, 0f, 0f, 0f, 215f,
                        0f, -0.83f, 0f, 0f, 208f,
                        0f, 0f, -0.78f, 0f, 196f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 3.5f)
        scale = nextScale
        offset = if (nextScale > 1f) offset + panChange else Offset.Zero
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .transformable(state = transformState, enabled = scale > 1f)
            .pointerInput(pageIndex, pageCount) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = if (scale > 1.2f) 1f else 2f
                        offset = Offset.Zero
                    },
                    onTap = { pos ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        when {
                            pos.x < w * 0.25f && pageIndex > 0 -> onPageChange(pageIndex - 1)
                            pos.x > w * 0.75f && pageIndex + 1 < pageCount -> onPageChange(pageIndex + 1)
                            else -> onTapCenter()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        if (rendering && pageBitmap == null) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        } else if (pageBitmap != null) {
            Image(
                bitmap = pageBitmap!!,
                contentDescription = "PDF страница ${pageIndex + 1}",
                contentScale = ContentScale.Fit,
                colorFilter = colorFilter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
        } else {
            Text(
                text = "Не удалось отобразить страницу PDF.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Subtle bottom page stepper pill for PDFs
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 6.dp)
            ) {
                IconButton(
                    onClick = { if (pageIndex > 0) onPageChange(pageIndex - 1) },
                    enabled = pageIndex > 0
                ) {
                    Icon(Icons.AutoMirrored.Rounded.NavigateBefore, contentDescription = "Предыдущая страница")
                }
                Text(
                    text = "${pageIndex + 1} / $pageCount",
                    style = MaterialTheme.typography.labelLarge
                )
                IconButton(
                    onClick = { if (pageIndex + 1 < pageCount) onPageChange(pageIndex + 1) },
                    enabled = pageIndex + 1 < pageCount
                ) {
                    Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = "Следующая страница")
                }
            }
        }
    }
}
