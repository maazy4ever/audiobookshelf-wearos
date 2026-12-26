package dev.shelfwatch.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.shelfwatch.Graph
import dev.shelfwatch.R

@Composable
fun Cover(itemId: String, modifier: Modifier = Modifier) {
    // Kein Dateizugriff bei jeder Neuzeichnung: Der Download-Status steht im Speicher
    val downloads by Graph.downloads.items.collectAsStateWithLifecycle()
    val cached = downloads[itemId]?.hasCover == true
    AsyncImage(
        model = if (cached) Graph.downloads.coverFile(itemId) else Graph.api.coverUrl(itemId, 160),
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Crop,
        placeholder = painterResource(R.drawable.ic_book),
        error = painterResource(R.drawable.ic_book),
    )
}
