package com.ruskcoder.messages.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ruskcoder.messages.MessagesApp
import com.ruskcoder.messages.data.model.Attachment
import com.ruskcoder.messages.imessage.describe
import com.ruskcoder.messages.ui.components.bubbles.BubbleColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import uniffi.imessage_core.FindMyFriend
import uniffi.imessage_core.ImException
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

private const val TAG = "LocationShareCard"
private const val MAP_WIDTH = 640
private const val MAP_HEIGHT = 360
private const val MAP_ZOOM = 15
private const val TILE_SIZE = 256
private const val TIME_REFRESH_MS = 60_000L

private val tileClient by lazy { OkHttpClient() }

/**
 * A live location in the thread: a picture of the map, who it is, and how long the share has left.
 *
 * Paints its own ground under the words: as an edge-to-edge attachment it has no bubble behind it.
 */
@Composable
internal fun LocationShareCard(attachment: Attachment.LocationShare, mine: Boolean, colors: BubbleColors) {
    val context = LocalContext.current
    val shares = remember { (context.applicationContext as MessagesApp).container.locationShares }
    val handle = attachment.senderHandle

    var friend by remember(handle) { mutableStateOf<FindMyFriend?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var invited by remember(handle) { mutableStateOf(false) }
    var acceptError by remember(handle) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val name by produceState(if (mine) "You" else handle?.substringAfter(':').orEmpty(), handle, mine) {
        if (!mine && handle != null) value = shares.name(handle)
    }
    LaunchedEffect(handle, mine, attachment.isRequest) {
        if (mine || handle == null || attachment.isRequest) return@LaunchedEffect
        while (true) {
            friend = shares.friend(handle)
            invited = shares.hasInvite(handle)
            now = System.currentTimeMillis()
            delay(TIME_REFRESH_MS)
        }
    }

    // Where they are now if Find My knows, or where they were when they sent this.
    val latitude = friend?.location?.latitude ?: attachment.latitude
    val longitude = friend?.location?.longitude ?: attachment.longitude

    Column(Modifier.width(260.dp).background(colors.background)) {
        if (!attachment.isRequest) StaticMap(latitude, longitude)
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)) {
            Text(
                name,
                color = colors.text,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                acceptError ?: shareStatus(attachment, friend, now),
                color = colors.text.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelSmall,
            )
            if (invited && handle != null) {
                Text(
                    "Accept",
                    color = colors.text,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(colors.text.copy(alpha = 0.12f))
                        .clickable {
                            scope.launch {
                                runCatching { shares.accept(handle) }
                                    .onSuccess {
                                        invited = false
                                        acceptError = null
                                        friend = shares.friend(handle)
                                    }
                                    .onFailure {
                                        acceptError = if (it is ImException.FindMyNeedsCode) {
                                            "Open Find My in Settings to verify first"
                                        } else {
                                            it.describe()
                                        }
                                    }
                            }
                        }
                        .padding(vertical = 8.dp),
                )
            }
        }
    }
}

private fun shareStatus(attachment: Attachment.LocationShare, friend: FindMyFriend?, now: Long): String {
    if (attachment.isRequest) return "Requested your location"
    if (friend == null) return "Shared location"
    if (friend.expiresMs == 0L) return "Sharing indefinitely"
    if (friend.expiresMs <= now) return "Sharing ended"
    val remaining = "${span(friend.expiresMs - now)} left"
    if (friend.createdMs <= 0L) return remaining
    return "Sharing for ${span(friend.expiresMs - friend.createdMs)} · $remaining"
}

private fun span(ms: Long): String {
    val minutes = (ms + 59_999L) / 60_000L
    return when {
        minutes >= 2880 -> "${minutes / 1440} days"
        minutes >= 1440 -> "1 day"
        minutes >= 60 -> {
            val hours = (minutes + 30) / 60
            "$hours hr"
        }
        else -> "$minutes min"
    }
}

@Composable
private fun StaticMap(latitude: Double?, longitude: Double?) {
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val map by produceState<ImageBitmap?>(null, latitude, longitude) {
        if (latitude == null || longitude == null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { mapImage(context, latitude, longitude) }
                .onFailure { Log.w(TAG, "could not draw the map: ${it.javaClass.simpleName}: ${it.message}") }
                .getOrNull()
        }
    }
    val filter = remember(dark) {
        if (dark) ColorFilter.colorMatrix(ColorMatrix(darkTileMatrix().array)) else null
    }
    Box(
        Modifier.fillMaxWidth().aspectRatio(MAP_WIDTH.toFloat() / MAP_HEIGHT)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        map?.let {
            Image(
                bitmap = it,
                contentDescription = "Map",
                contentScale = ContentScale.Crop,
                colorFilter = filter,
                modifier = Modifier.fillMaxWidth().aspectRatio(MAP_WIDTH.toFloat() / MAP_HEIGHT),
            )
        }
        if (latitude != null && longitude != null) {
            Box(Modifier.size(18.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Box(Modifier.size(13.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}

/**
 * OpenStreetMap has no picture-of-a-place service, so this stitches one from the tiles around the
 * point and keeps it, which also spares their servers the same request every time a thread is drawn.
 */
private fun mapImage(context: Context, latitude: Double, longitude: Double): ImageBitmap {
    val directory = File(context.cacheDir, "location_maps").apply { mkdirs() }
    val file = File(directory, String.format(Locale.US, "%.4f_%.4f.png", latitude, longitude))
    if (file.exists()) {
        BitmapFactory.decodeFile(file.path)?.let { return it.asImageBitmap() }
    }

    val worldSize = TILE_SIZE * 2.0.pow(MAP_ZOOM)
    val radians = latitude * PI / 180
    val left = (longitude + 180) / 360 * worldSize - MAP_WIDTH / 2.0
    val top = (1 - ln(tan(radians) + 1 / cos(radians)) / PI) / 2 * worldSize - MAP_HEIGHT / 2.0

    val picture = Bitmap.createBitmap(MAP_WIDTH, MAP_HEIGHT, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(picture)
    val tiles = 2.0.pow(MAP_ZOOM).toInt()
    for (x in floor(left / TILE_SIZE).toInt()..floor((left + MAP_WIDTH - 1) / TILE_SIZE).toInt()) {
        for (y in floor(top / TILE_SIZE).toInt()..floor((top + MAP_HEIGHT - 1) / TILE_SIZE).toInt()) {
            if (y !in 0 until tiles) continue
            val tile = fetchTile(context, x.mod(tiles), y) ?: error("tile $x,$y did not load")
            canvas.drawBitmap(tile, (x * TILE_SIZE - left).toFloat(), (y * TILE_SIZE - top).toFloat(), null)
            tile.recycle()
        }
    }
    file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return picture.asImageBitmap()
}

private fun fetchTile(context: Context, x: Int, y: Int): Bitmap? {
    val request = Request.Builder()
        .url("https://tile.openstreetmap.org/$MAP_ZOOM/$x/$y.png")
        // OpenStreetMap's tile policy asks every client to identify itself.
        .header("User-Agent", context.packageName)
        .build()
    return tileClient.newCall(request).execute().use { response ->
        if (response.isSuccessful) response.body?.byteStream()?.let(BitmapFactory::decodeStream) else null
    }
}

/**
 * Inverts map tiles for dark mode, then turns the hue halfway round. Inverting alone is what makes
 * the ocean red: pale blue's opposite is dark orange-red, and the rotation brings it back to blue.
 */
internal fun darkTileMatrix(): android.graphics.ColorMatrix {
    val invert = android.graphics.ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val hue = android.graphics.ColorMatrix(
        floatArrayOf(
            -0.574f, 1.430f, 0.144f, 0f, 0f,
            0.426f, 0.430f, 0.144f, 0f, 0f,
            0.426f, 1.430f, -0.856f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    hue.preConcat(invert)
    return hue
}
