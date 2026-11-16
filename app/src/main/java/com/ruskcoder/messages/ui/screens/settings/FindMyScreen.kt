package com.ruskcoder.messages.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.text.format.DateUtils
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ruskcoder.messages.data.model.Contact
import com.ruskcoder.messages.data.repository.ContactsRepository
import com.ruskcoder.messages.imessage.Handles
import com.ruskcoder.messages.imessage.IMessageService
import com.ruskcoder.messages.imessage.describe
import com.ruskcoder.messages.ui.components.FrostedPage
import com.ruskcoder.messages.ui.components.SectionInset
import com.ruskcoder.messages.ui.components.darkTileMatrix
import com.ruskcoder.messages.ui.components.settings.SettingsGroup
import com.ruskcoder.messages.ui.components.settings.SettingsRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import uniffi.imessage_core.FindMyLocation
import uniffi.imessage_core.FindMySnapshot
import uniffi.imessage_core.ImException
import uniffi.imessage_core.PhoneTarget
import java.io.File

/** How often the page asks again, and how soon when Apple says a location is on its way. */
private const val REFRESH_MS = 30_000L
private const val LOCATING_REFRESH_MS = 5_000L

private val MAP_HEIGHT = 280.dp

/** Starting and stopping a share have no known call yet: neither rustpush nor OpenBubbles makes one. */
private const val SHARING_UNAVAILABLE =
    "This app can't change who you share with yet. Use Find My on your iPhone or Mac."

/** Apple's verification codes are a fixed length, so a complete one needs no confirming. */
private const val CODE_LENGTH = 6

/** One dot on the map, whichever kind of thing it stands for. */
private data class Pin(val id: String, val location: FindMyLocation, val isFriend: Boolean)

/**
 * People sharing their location with this account and the account's own devices, on a map. Ported
 * from OpenBubbles' `findmy_page.dart`, which is also where the choice of OpenStreetMap comes from.
 */
@Composable
fun FindMyScreen(
    imessageService: IMessageService,
    contactsRepository: ContactsRepository,
    onBack: () -> Unit,
) {
    var snapshot by remember { mutableStateOf<FindMySnapshot?>(null) }
    var contacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(true) }
    var refreshRequest by remember { mutableIntStateOf(0) }
    var selectedFriend by remember { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf<FindMyLocation?>(null) }
    var needsCode by remember { mutableStateOf(false) }
    var codeSent by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var smsTargets by remember { mutableStateOf<List<PhoneTarget>>(emptyList()) }
    var invites by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Who has had their answer, for good: this outlives the page and the process.
    val prompts = remember { context.getSharedPreferences("find_my_share_prompts", Context.MODE_PRIVATE) }
    var answered by remember { mutableStateOf(prompts.all.keys.toSet()) }

    fun sendSms(targetId: UInt) {
        scope.launch {
            runCatching { imessageService.session().findMySendSms(targetId) }
                .onSuccess {
                    smsTargets = emptyList()
                    codeSent = true
                    error = null
                }
                .onFailure { error = it.describe() }
        }
    }

    LaunchedEffect(Unit) {
        contacts = runCatching { contactsRepository.loadContacts() }.getOrDefault(emptyList())
    }

    LaunchedEffect(refreshRequest, selectedFriend) {
        while (true) {
            refreshing = true
            invites = runCatching { imessageService.session().findMyInvites() }.getOrDefault(invites)
            val result = runCatching { imessageService.session().findMyRefresh(selectedFriend) }
            refreshing = false
            result.onSuccess {
                snapshot = it
                error = null
            }
            // Stops rather than retries: this is mostly Apple refusing the account, and asking
            // again every few seconds would only make that worse. The refresh button tries again.
            val failure = result.exceptionOrNull()
            if (failure is ImException.FindMyNeedsCode) {
                needsCode = true
                error = null
                break
            }
            if (failure != null) {
                error = failure.describe()
                break
            }
            needsCode = false
            val waiting = snapshot?.friends.orEmpty().any { it.locating || it.location == null }
            delay(if (waiting && selectedFriend != null) LOCATING_REFRESH_MS else REFRESH_MS)
        }
    }

    val friends = snapshot?.friends.orEmpty()
    val followers = snapshot?.followers.orEmpty()
    val devices = snapshot?.devices.orEmpty()
    val pins = friends.mapNotNull { friend -> friend.location?.let { Pin(friend.id, it, true) } } +
        devices.mapNotNull { device -> device.location?.let { Pin(device.id, it, false) } }

    FrostedPage(
        title = { Text("Find My", fontWeight = FontWeight.SemiBold, fontSize = 20.sp) },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        },
        actions = {
            if (refreshing) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(12.dp).size(24.dp))
            } else {
                IconButton(onClick = { refreshRequest++ }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(MAP_HEIGHT).padding(horizontal = SectionInset).clipToBounds()) {
                FindMyMap(
                    pins = pins,
                    focused = focused,
                    onPinClick = { pin ->
                        focused = pin.location
                        if (pin.isFriend) selectedFriend = pin.id
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // The attribution OpenStreetMap asks of anyone showing its tiles.
                Text(
                    "© OpenStreetMap contributors",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                )
            }
            Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 32.dp)) {
                error?.let { message ->
                    SettingsGroup(title = "Find My is unavailable") {
                        SettingsRow(title = message)
                    }
                }
                if (needsCode) {
                    SettingsGroup(title = "Verify your Apple Account") {
                        if (!codeSent && smsTargets.isEmpty()) {
                            // Waits to be asked, so just opening this page never pops a prompt up
                            // on every device on the account.
                            SettingsRow(
                                title = "Send a code to your devices",
                                onClick = {
                                    scope.launch {
                                        runCatching { imessageService.session().findMySendCode() }
                                            .onSuccess {
                                                codeSent = true
                                                error = null
                                            }
                                            .onFailure { error = it.describe() }
                                    }
                                },
                            )
                        }
                        smsTargets.forEach { target ->
                            SettingsRow(
                                title = target.number,
                                onClick = { sendSms(target.id) },
                            )
                        }
                        if (smsTargets.isEmpty()) {
                            SettingsRow(
                                title = if (codeSent) "Text a code to a phone number instead" else "Text a code to a phone number",
                                onClick = {
                                    scope.launch {
                                        runCatching { imessageService.session().findMySmsOptions() }
                                            .onSuccess { options ->
                                                error = null
                                                when {
                                                    options.alreadySent -> codeSent = true
                                                    options.targets.size == 1 -> sendSms(options.targets.first().id)
                                                    options.targets.isEmpty() -> error = "This account has no trusted phone number"
                                                    else -> smsTargets = options.targets
                                                }
                                            }
                                            .onFailure { error = it.describe() }
                                    }
                                },
                            )
                        }
                        if (codeSent) {
                            OutlinedTextField(
                                value = code,
                                onValueChange = { entered ->
                                    code = entered.filter(Char::isDigit).take(CODE_LENGTH)
                                    if (code.length == CODE_LENGTH) {
                                        val submitted = code
                                        code = ""
                                        scope.launch {
                                            runCatching { imessageService.session().findMySubmitCode(submitted) }
                                                .onSuccess {
                                                    needsCode = false
                                                    codeSent = false
                                                    error = null
                                                    refreshRequest++
                                                }
                                                .onFailure { error = it.describe() }
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                singleLine = true,
                                label = { Text("Code") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            )
                        }
                    }
                }
                if (snapshot != null) {
                    SettingsGroup(title = "People") {
                        if (friends.isEmpty() && invites.isEmpty()) SettingsRow(title = "No one is sharing with you")
                        invites.forEach { handle ->
                            SettingsRow(
                                icon = Icons.Outlined.Person,
                                title = contactsRepository.contactForHandle(handle, contacts)?.name ?: handle.substringAfter(':'),
                                description = "Accept from their message in the chat",
                            )
                        }
                        friends.forEach { friend ->
                            val handle = friend.handles.firstOrNull().orEmpty()
                            SettingsRow(
                                icon = Icons.Outlined.Person,
                                title = contactsRepository.contactForHandle(handle, contacts)?.name ?: handle,
                                description = when {
                                    friend.location != null -> friend.location?.summary()
                                    friend.locating -> "Locating…"
                                    else -> "No location"
                                },
                                onClick = {
                                    selectedFriend = friend.id
                                    friend.location?.let { focused = it }
                                },
                            )
                            val sharingBack = followers.any { follower ->
                                follower.handles.any { Handles.key(it) == Handles.key(handle) }
                            }
                            if (!sharingBack && Handles.key(handle) !in answered) {
                                val name = contactsRepository.contactForHandle(handle, contacts)?.name ?: handle.substringAfter(':')
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    Text(
                                        "$name is sharing their location with you. Would you like to share yours?",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        FilledTonalButton(
                                            onClick = { error = SHARING_UNAVAILABLE },
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Share") }
                                        FilledTonalButton(
                                            onClick = {
                                                val key = Handles.key(handle)
                                                prompts.edit().putBoolean(key, true).apply()
                                                answered = answered + key
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Don't Share") }
                                    }
                                }
                            }
                        }
                    }
                    SettingsGroup(title = "Sharing with") {
                        if (followers.isEmpty()) SettingsRow(title = "You aren't sharing with anyone")
                        followers.forEach { follower ->
                            val handle = follower.handles.firstOrNull().orEmpty()
                            SettingsRow(
                                icon = Icons.Outlined.Person,
                                title = contactsRepository.contactForHandle(handle, contacts)?.name ?: handle.substringAfter(':'),
                                trailing = {
                                    IconButton(onClick = { error = SHARING_UNAVAILABLE }) {
                                        Icon(Icons.Outlined.PersonOff, contentDescription = "Stop sharing")
                                    }
                                },
                            )
                        }
                    }
                    SettingsGroup(title = "Devices") {
                        if (devices.isEmpty()) SettingsRow(title = "No devices")
                        devices.forEach { device ->
                            val battery = device.batteryLevel?.takeIf { it > 0 }?.let { "${(it * 100).toInt()}%" }
                            SettingsRow(
                                icon = if (device.isMac) Icons.Outlined.Laptop else Icons.Outlined.PhoneIphone,
                                title = device.name,
                                description = listOfNotNull(battery, device.location?.summary() ?: "No location").joinToString(" · "),
                                onClick = { device.location?.let { focused = it } },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun FindMyLocation.summary(): String {
    val age = DateUtils.getRelativeTimeSpanString(timestampMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    return listOfNotNull(address, age.toString()).joinToString(" · ")
}

/** osmdroid's own view, set up to keep its tile cache in app storage and identify itself to OSM. */
@Composable
private fun FindMyMap(
    pins: List<Pin>,
    focused: FindMyLocation?,
    onPinClick: (Pin) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // From the app's theme rather than the system's, which the app can be set to disagree with.
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cornerPx = with(LocalDensity.current) { 22.dp.toPx() }
    val friendColor = MaterialTheme.colorScheme.primary.toArgb()
    val deviceColor = MaterialTheme.colorScheme.tertiary.toArgb()
    val currentOnPinClick by rememberUpdatedState(onPinClick)

    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            // A drag that starts on the map moves the map; the page scrolls from everywhere else.
            setOnTouchListener { view, _ ->
                view.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            minZoomLevel = 3.0
            controller.setZoom(3.0)
            if (dark) overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(darkTileMatrix()))
            // Compose does not clip a platform view, and this one paints tiles past its own edges,
            // up over the page's bar. Only the view's own outline stops that.
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                }
            }
            clipToOutline = true
        }
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, map) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            map.onDetach()
        }
    }

    // Framed once, when the first locations arrive. After that the map is the user's to move.
    var framed by remember { mutableStateOf(false) }
    LaunchedEffect(pins) {
        if (framed || pins.isEmpty()) return@LaunchedEffect
        framed = true
        val points = pins.map { GeoPoint(it.location.latitude, it.location.longitude) }
        map.post {
            if (points.size == 1) {
                map.controller.setZoom(15.0)
                map.controller.setCenter(points.first())
            } else {
                map.zoomToBoundingBox(BoundingBox.fromGeoPointsSafe(points), false, 96)
            }
        }
    }

    LaunchedEffect(focused) {
        focused?.let { map.controller.animateTo(GeoPoint(it.latitude, it.longitude), 15.0, 600L) }
    }

    AndroidView(
        factory = { map },
        modifier = modifier,
        update = { view ->
            view.overlays.removeAll { it is Marker }
            pins.forEach { pin ->
                view.overlays += Marker(view).apply {
                    position = GeoPoint(pin.location.latitude, pin.location.longitude)
                    icon = dot(view.context, if (pin.isFriend) friendColor else deviceColor)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    setOnMarkerClickListener { _, _ ->
                        currentOnPinClick(pin)
                        true
                    }
                }
            }
            view.invalidate()
        },
    )
}

/** A filled dot with a white ring, so it holds up against any part of the map. */
private fun dot(context: Context, color: Int): BitmapDrawable {
    val size = (22 * context.resources.displayMetrics.density).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val center = size / 2f
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(center, center, center, paint)
    paint.color = color
    canvas.drawCircle(center, center, center * 0.75f, paint)
    return BitmapDrawable(context.resources, bitmap)
}
