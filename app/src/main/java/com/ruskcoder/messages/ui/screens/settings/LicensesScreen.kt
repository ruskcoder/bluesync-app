package com.ruskcoder.messages.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ruskcoder.messages.R
import com.ruskcoder.messages.ui.components.FrostedPage
import com.ruskcoder.messages.ui.components.FrostedSection
import com.ruskcoder.messages.ui.components.settings.SettingsGroup
import com.ruskcoder.messages.ui.components.settings.SettingsPage
import com.ruskcoder.messages.ui.components.settings.SettingsRow
import com.ruskcoder.messages.ui.components.settings.SettingsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Every third-party component the app ships, with its license text.
 *
 * MIT, BSD, ISC and Apache ask for their text to travel with the binary, and MPL and the GPL family
 * for the source to be findable; this screen is where both live. Two files feed it:
 * - `assets/licenses/rust.json`: the Rust core's crates and the C libraries built beside it, written
 *   by `scripts/gen-rust-licenses.py`;
 * - `res/raw/aboutlibraries.json`: the Gradle libraries, which the AboutLibraries plugin collects at
 *   build time.
 */
private class Component(
    val name: String,
    val version: String,
    val license: String,
    /** The license texts themselves. Empty when only [url] is known. */
    val texts: List<String>,
    val url: String?,
)

private class Sources(val rust: List<Component>, val android: List<Component>)

private const val REPO = "https://github.com/ruskcoder/bluesync-app"

/** The app's own license, and assets it carries under someone else's. Links, not copies. */
private val OWN = listOf(
    Component("BlueSync", "", "SSPL-1.0", emptyList(), "$REPO/blob/main/LICENSE"),
    Component("OpenPigeon game posters and Cryption", "", "AGPL-3.0", emptyList(), "$REPO/blob/main/NOTICE.md"),
    Component("OpenBubbles keystore and extension interfaces", "", "Apache-2.0", emptyList(), "$REPO/blob/main/NOTICE.md"),
    Component("pypush", "", "SSPL-1.0", emptyList(), "$REPO/blob/main/NOTICE.md"),
)

private const val CardRadius = 22

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var sources by remember { mutableStateOf<Sources?>(null) }
    var open by remember { mutableStateOf<Component?>(null) }

    LaunchedEffect(Unit) { sources = withContext(Dispatchers.IO) { load(context) } }

    open?.let { shown ->
        BackHandler { open = null }
        LicenseText(shown, onBack = { open = null })
        return
    }

    fun select(component: Component) {
        if (component.texts.isEmpty() && component.url != null) openUrl(context, component.url) else open = component
    }

    // Lazy, unlike other settings pages: the two lists together run to several hundred rows.
    FrostedPage(
        title = { Text("Open source licenses", fontWeight = FontWeight.SemiBold, fontSize = 20.sp) },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.padding(padding).fillMaxSize()) {
            group("BlueSync", OWN, ::select)
            sources?.let {
                group("Rust core", it.rust, ::select)
                group("Android libraries", it.android, ::select)
            }
        }
    }
}

/**
 * A run of rows that reads as one settings card but composes only what is on screen: each row is
 * its own piece of glass, square where it meets a neighbour.
 */
private fun LazyListScope.group(title: String, components: List<Component>, onSelect: (Component) -> Unit) {
    if (components.isEmpty()) return
    item(key = "header/$title") {
        SettingsSection(title)
    }
    itemsIndexed(components, key = { i, _ -> "$title/$i" }) { i, component ->
        val top = if (i == 0) CardRadius.dp else 0.dp
        val bottom = if (i == components.lastIndex) CardRadius.dp else 0.dp
        FrostedSection(
            modifier = Modifier.padding(bottom = if (i == components.lastIndex) 20.dp else 0.dp),
            shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        ) {
            SettingsRow(
                title = component.name,
                trailing = { LicenseTag(component.license) },
                chevron = true,
                onClick = { onSelect(component) },
            )
        }
    }
}

@Composable
private fun LicenseTag(license: String) {
    Text(
        license,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.padding(start = 8.dp),
    )
}

@Composable
private fun LicenseText(component: Component, onBack: () -> Unit) {
    val context = LocalContext.current
    val heading = listOf(component.version, component.license).filter { it.isNotEmpty() }.joinToString(" · ")
    SettingsPage(title = component.name, onBack = onBack) {
        if (heading.isNotEmpty()) SettingsSection(heading)
        component.texts.forEach { text ->
            FrostedSection(modifier = Modifier.padding(bottom = 12.dp)) {
                Text(
                    text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        component.url?.let { url ->
            SettingsGroup {
                SettingsRow(title = "Project page", chevron = true, onClick = { openUrl(context, url) })
            }
        }
    }
}

private fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // No browser at all is rare but possible; better a no-op than a crash.
    runCatching { context.startActivity(intent) }.onFailure { if (it !is ActivityNotFoundException) throw it }
}

private fun load(context: Context): Sources {
    val json = Json { ignoreUnknownKeys = true }

    val rust = runCatching {
        val text = context.assets.open("licenses/rust.json").bufferedReader().use { it.readText() }
        val root = json.parseToJsonElement(text).jsonObject
        val texts = root["texts"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        root["libraries"]!!.jsonArray.map { element ->
            val o = element.jsonObject
            Component(
                name = o.string("name").orEmpty(),
                version = o.string("version").orEmpty(),
                license = o.string("license").orEmpty(),
                texts = o["texts"]?.jsonArray?.mapNotNull { texts[it.jsonPrimitive.content] }.orEmpty(),
                url = o.string("repository")?.takeIf { it.isNotEmpty() },
            )
        }
    }.getOrDefault(emptyList())

    val android = runCatching {
        val text = context.resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { it.readText() }
        val root = json.parseToJsonElement(text).jsonObject
        val licenses = root["licenses"]?.jsonObject.orEmpty()
        root["libraries"]!!.jsonArray.map { element ->
            val o = element.jsonObject
            val known = (o["licenses"] as? JsonArray).orEmpty().mapNotNull { licenses[it.jsonPrimitive.content]?.jsonObject }
            Component(
                name = o.string("name") ?: o.string("uniqueId").orEmpty(),
                version = o.string("artifactVersion").orEmpty(),
                license = known.joinToString(", ") { it.string("spdxId") ?: it.string("name").orEmpty() },
                texts = known.mapNotNull { it.string("content") },
                url = o.string("website") ?: known.firstNotNullOfOrNull { it.string("url") },
            )
        }.sortedBy { it.name.lowercase() }
    }.getOrDefault(emptyList())

    return Sources(rust, android)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
