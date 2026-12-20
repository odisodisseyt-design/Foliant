package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.BookRecord
import com.example.ui.theme.BookCoverPalettes
import com.example.ui.theme.LiterataFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

@Composable
fun BookCoverArt(
    book: BookRecord,
    coverFile: File?,
    modifier: Modifier = Modifier
) {
    val coverPath = coverFile?.absolutePath
    var coverBitmap by remember(coverPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(coverPath) {
        coverBitmap = if (coverPath != null) {
            withContext(Dispatchers.IO) {
                val file = File(coverPath)
                if (file.exists()) {
                    runCatching {
                        BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
                    }.getOrNull()
                } else {
                    null
                }
            }
        } else {
            null
        }
    }

    val paletteIndex = abs(book.title.hashCode()) % BookCoverPalettes.size
    val (bgColor, fgColor) = BookCoverPalettes[paletteIndex]
    val shape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 10.dp, bottomEnd = 10.dp)

    Box(
        modifier = modifier
            .aspectRatio(0.68f)
            .shadow(4.dp, shape, clip = false)
            .clip(shape)
            .background(bgColor)
            .border(0.5.dp, Color.Black.copy(alpha = 0.14f), shape)
    ) {
        val bitmap = coverBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "Обложка книги ${book.title}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // Subtle book spine crease highlight
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(8.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.22f),
                                Color.White.copy(alpha = 0.12f),
                                Color.Transparent
                            )
                        )
                    )
            )
        } else {
            // Tactile linen cloth hardcover fallback
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                bgColor.copy(alpha = 0.96f),
                                Color(
                                    red = (bgColor.red * 0.80f).coerceIn(0f, 1f),
                                    green = (bgColor.green * 0.80f).coerceIn(0f, 1f),
                                    blue = (bgColor.blue * 0.80f).coerceIn(0f, 1f)
                                )
                            )
                        )
                    )
            )
            // Spine shadow edge
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(10.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.30f),
                                Color.White.copy(alpha = 0.08f),
                                Color.Transparent
                            )
                        )
                    )
            )
            // Inner gold-foil frame
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                    .border(0.75.dp, fgColor.copy(alpha = 0.28f), RoundedCornerShape(4.dp))
                    .padding(8.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = book.bookFormat.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = fgColor.copy(alpha = 0.72f),
                            letterSpacing = 1.2.sp,
                            fontSize = 9.sp
                        )
                    )
                    Column {
                        Text(
                            text = book.title,
                            fontFamily = LiterataFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            color = fgColor,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (book.author.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = book.author,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = fgColor.copy(alpha = 0.78f),
                                    fontSize = 10.sp
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }
            }
        }

        // Format badge pill bottom-right when cover art is shown
        if (coverBitmap != null) {
            Surface(
                color = Color.Black.copy(alpha = 0.62f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
            ) {
                Text(
                    text = book.bookFormat.label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White,
                        fontSize = 9.sp,
                        letterSpacing = 0.6.sp
                    ),
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }
    }
}
