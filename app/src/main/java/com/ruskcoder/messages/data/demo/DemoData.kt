package com.ruskcoder.messages.data.demo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.core.net.toUri
import com.ruskcoder.messages.data.datastore.SettingsRepository
import com.ruskcoder.messages.data.model.Attachment
import com.ruskcoder.messages.data.model.ChatIdentity
import com.ruskcoder.messages.data.model.DeliveryStatus
import com.ruskcoder.messages.data.model.GroupMember
import com.ruskcoder.messages.data.model.Message
import com.ruskcoder.messages.data.model.ReplyPreview
import com.ruskcoder.messages.data.model.colorFor
import com.ruskcoder.messages.data.model.initialsFor
import com.ruskcoder.messages.data.db.toEntity
import com.ruskcoder.messages.data.repository.ChatRepository
import com.ruskcoder.messages.data.repository.IMessageChatFields
import com.ruskcoder.messages.imessage.Handles
import com.ruskcoder.messages.util.formatClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The conversations behind "Try without signing in".
 *
 * Demo mode is the app with no Apple Account behind it: someone can see what it does before they
 * have a Mac to hand, and Play's reviewers can get past setup. Every conversation is written
 * without an Apple identity — no participants and no sender handle — and that alone keeps it off
 * the network: [com.ruskcoder.messages.imessage.IMessageSender] finds no target for such a chat
 * and stores sends, tapbacks and edits locally instead.
 *
 * Everyone here is made up. Phone numbers are in 555-01xx, which is reserved for fiction, so none
 * of them can match a real contact in the address book.
 */
object DemoData {

    const val PROFILE_NAME = "Alex Morgan"

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    private data class Person(val name: String, val phone: String) {
        val handle: String get() = Handles.key(phone)
        val member: GroupMember get() = GroupMember(
            id = handle,
            name = name,
            initials = initialsFor(name),
            color = colorFor(name),
            phone = phone,
        )
        val identity: ChatIdentity get() = ChatIdentity(
            id = handle,
            name = name,
            color = colorFor(name),
            initials = initialsFor(name),
            group = false,
        )
    }

    private val maya = Person("Maya Chen", "+15555550101")
    private val jordan = Person("Jordan Lee", "+15555550102")
    private val priya = Person("Priya Patel", "+15555550103")
    private val sam = Person("Sam Rivera", "+15555550104")
    private val mom = Person("Mom", "+15555550105")
    private val leo = Person("Leo Park", "+15555550106")
    private val nina = Person("Nina Alvarez", "+15555550107")

    private fun group(id: String, name: String, people: List<Person>) = ChatIdentity(
        id = id,
        name = name,
        color = colorFor(name),
        initials = initialsFor(name),
        group = true,
        members = people.map { it.member },
    )

    private val tripGroup = group("demo-group-trip", "Weekend Trip 🏕️", listOf(maya, jordan, priya))
    private val bookGroup = group("demo-group-books", "Book Club", listOf(nina, leo, priya, sam))

    /** No Apple identity: what keeps every send in these chats local. */
    private val local = IMessageChatFields(participants = null, senderHandle = null, groupId = null, service = null)

    /** Writes the demo conversations. Safe to call again; existing rows are kept. */
    suspend fun seed(context: Context, chats: ChatRepository, settings: SettingsRepository) {
        val now = System.currentTimeMillis()
        val media = withContext(Dispatchers.IO) { DemoMedia(context).also { it.write() } }

        // Oldest first, so the list ends up ordered by each chat's last message.
        bookClub(chats, now - 3 * DAY)
        nina(chats, now - 2 * DAY)
        leoChat(chats, now - DAY - 3 * HOUR)
        samChat(chats, now - 20 * HOUR, media)
        momChat(chats, now - 6 * HOUR)
        priyaChat(chats, now - 3 * HOUR, media)
        jordanChat(chats, now - 90 * MINUTE)
        trip(chats, now - 50 * MINUTE, media)
        mayaChat(chats, now - 12 * MINUTE, media)

        chats.setPinned(maya.handle, true)
        chats.setPinned(tripGroup.id, true)
        chats.setPinned(jordan.handle, true)
        chats.setPinned(mom.handle, true)

        settings.update {
            it.copy(
                demoMode = true,
                profileName = it.profileName.ifBlank { PROFILE_NAME },
                // Nothing is delivered in the background in demo mode, so there is nothing to warn about.
                batteryBannerDismissed = true,
            )
        }
    }

    /** Takes the demo conversations back out, for when a real account is set up. */
    suspend fun clear(context: Context, chats: ChatRepository, settings: SettingsRepository) {
        val ids = listOf(maya, jordan, priya, sam, mom, leo, nina).map { it.handle } +
            listOf(tripGroup.id, bookGroup.id)
        ids.forEach { chats.deleteChat(it) }
        withContext(Dispatchers.IO) { File(context.filesDir, DemoMedia.DIR).deleteRecursively() }
        settings.update { it.copy(demoMode = false) }
    }

    // --- Conversations --------------------------------------------------------------------------

    private suspend fun mayaChat(chats: ChatRepository, start: Long, media: DemoMedia) {
        val t = Clock(start)
        val them = maya
        val missed = call("m-maya-0", start - 5 * HOUR, mine = false, video = true, minutes = 0, missed = true)
        val plans = text("m-maya-1", "are we still on for dinner tonight?", mine = false, at = t.next(0))
        val yes = text("m-maya-2", "yes!! 7:30 at that ramen place?", mine = true, at = t.next(1))
        val photo = image("m-maya-3", media.ramen, mine = false, at = t.next(1))
        val reply = text(
            "m-maya-4", "omg that's the one. I've been craving it all week",
            mine = true, at = t.next(1),
            replyTo = ReplyPreview(photo.id, them.name, "Photo", mine = false),
        )
        val edited = text("m-maya-5", "I'll grab us a table if I get there first", mine = false, at = t.next(2), edited = true)
        val late = text("m-maya-6", "running 5 min late, save me a seat 🏃‍♀️", mine = true, at = t.next(3), status = DeliveryStatus.READ)
        write(chats, them.identity, listOf(missed, plans, yes, photo, reply, edited, late), unread = false)
        chats.toggleReaction(them.handle, yes.id, "❤️", them.handle)
        chats.toggleReaction(them.handle, photo.id, "‼️", com.ruskcoder.messages.data.model.LOCAL_SENDER)
        chats.toggleReaction(them.handle, late.id, "👍", them.handle)
    }

    private suspend fun trip(chats: ChatRepository, start: Long, media: DemoMedia) {
        val t = Clock(start)
        val g = tripGroup
        val list = listOf(
            call("m-trip-0", start - 2 * HOUR, mine = true, video = true, minutes = 65),
            text("m-trip-1", "cabin is officially booked for the trip 🎉", mine = false, sender = priya, at = t.next(0)),
            image("m-trip-2", media.lake, mine = false, sender = priya, at = t.next(1)),
            text("m-trip-3", "that view is unreal", mine = false, sender = jordan, at = t.next(1)),
            text("m-trip-4", "I'll bring the speaker and snacks", mine = true, at = t.next(2), status = DeliveryStatus.READ),
            text("m-trip-5", "who's driving? I can take 3 people", mine = false, sender = maya, at = t.next(3)),
            text(
                "m-trip-6", "me! leaving friday at 5",
                mine = true, at = t.next(1), status = DeliveryStatus.READ,
                replyTo = ReplyPreview("m-trip-5", maya.name, "who's driving? I can take 3 people", mine = false),
            ),
            text("m-trip-7", "perfect, see everyone friday 🚗", mine = false, sender = jordan, at = t.next(2)),
        )
        write(chats, g, list, unread = true)
        chats.toggleReaction(g.id, "m-trip-1", "❤️", maya.handle)
        chats.toggleReaction(g.id, "m-trip-1", "❤️", jordan.handle)
        chats.toggleReaction(g.id, "m-trip-2", "‼️", com.ruskcoder.messages.data.model.LOCAL_SENDER)
        chats.toggleReaction(g.id, "m-trip-4", "😂", priya.handle)
    }

    private suspend fun jordanChat(chats: ChatRepository, start: Long) {
        val t = Clock(start)
        val call = Message.Call(
            id = "m-jordan-1",
            mine = true,
            time = formatClock(t.peek()),
            createdAt = t.next(0),
            title = "FaceTime Video",
            detail = "24 mins",
            missed = false,
            video = true,
            seconds = 24 * 60L,
        )
        val list = listOf(
            call,
            text("m-jordan-2", "good catching up! the new place looks amazing", mine = false, at = t.next(26)),
            text("m-jordan-3", "thanks! come visit after the trip, the couch is yours", mine = true, at = t.next(2), status = DeliveryStatus.DELIVERED),
        )
        write(chats, jordan.identity, list, unread = false)
    }

    private suspend fun priyaChat(chats: ChatRepository, start: Long, media: DemoMedia) {
        val t = Clock(start)
        val list = listOf(
            text("m-priya-1", "did you see the photos from saturday?", mine = false, at = t.next(0)),
            Message.AttachmentMessage(
                id = "m-priya-2",
                mine = false,
                time = formatClock(t.peek()),
                createdAt = t.next(1),
                attachment = Attachment.MediaGroup(
                    items = listOf(media.sunset, media.city, media.lake, media.ramen),
                ),
            ),
            Message.Audio(
                id = "m-priya-3",
                mine = false,
                time = formatClock(t.peek()),
                createdAt = t.next(2),
                uri = media.voice,
                duration = DemoMedia.VOICE_SECONDS.toFloat(),
                waveform = DemoMedia.waveform(),
                transcript = "Okay these came out so good, the sunset one is going on my wall.",
            ),
            text("m-priya-4", "these are so good, send me the sunset one!", mine = true, at = t.next(3), status = DeliveryStatus.READ),
            image("m-priya-5", media.sunset, mine = false, at = t.next(1)),
        )
        write(chats, priya.identity, list, unread = true)
        chats.toggleReaction(priya.handle, "m-priya-4", "❤️", priya.handle)
    }

    private suspend fun momChat(chats: ChatRepository, start: Long) {
        val t = Clock(start)
        val list = listOf(
            call("m-mom-0", start - DAY, mine = false, video = false, minutes = 12),
            text("m-mom-1", "Did you land ok? How was the trip?", mine = false, at = t.next(0)),
            text("m-mom-2", "just landed! heading home now", mine = true, at = t.next(4), status = DeliveryStatus.READ),
            text("m-mom-3", "Call me when you get in ❤️", mine = false, at = t.next(1)),
        )
        write(chats, mom.identity, list, unread = false)
        chats.toggleReaction(mom.handle, "m-mom-3", "❤️", com.ruskcoder.messages.data.model.LOCAL_SENDER)
    }

    private suspend fun samChat(chats: ChatRepository, start: Long, media: DemoMedia) {
        val t = Clock(start)
        val list = listOf(
            text("m-sam-1", "rematch?? I want my title back", mine = false, at = t.next(0)),
            Message.AttachmentMessage(
                id = "m-sam-2",
                mine = true,
                time = formatClock(t.peek()),
                createdAt = t.next(2),
                status = DeliveryStatus.DELIVERED,
                attachment = Attachment.GameInvite(
                    gameId = "pool",
                    gameName = "8 Ball",
                    sessionId = "demo-session-pool",
                    caption = "8 Ball",
                    subcaption = "Your move",
                    previewPath = media.pool,
                ),
            ),
            text("m-sam-3", "you're going down 🎱", mine = false, at = t.next(1)),
        )
        write(chats, sam.identity, list, unread = false)
    }

    private suspend fun leoChat(chats: ChatRepository, start: Long) {
        val t = Clock(start)
        val list = listOf(
            text("m-leo-1", "can you send me the slides from today?", mine = false, at = t.next(0)),
            text("m-leo-2", "sent them to your email!", mine = true, at = t.next(12), status = DeliveryStatus.READ),
            call("m-leo-0", start - 2 * HOUR, mine = true, video = false, minutes = 6),
            text("m-leo-3", "lifesaver, thank you", mine = false, at = t.next(3)),
        )
        write(chats, leo.identity, list, unread = false)
    }

    private suspend fun nina(chats: ChatRepository, start: Long) {
        val t = Clock(start)
        val list = listOf(
            text("m-nina-1", "happy birthday!! 🎂🎈", mine = true, at = t.next(0), status = DeliveryStatus.READ),
            text("m-nina-2", "aww thank you!! miss you", mine = false, at = t.next(40)),
            call("m-nina-3", t.next(5), mine = false, video = false, minutes = 18),
        )
        write(chats, nina.identity, list, unread = false)
    }

    private suspend fun bookClub(chats: ChatRepository, start: Long) {
        val t = Clock(start)
        val list = listOf(
            text("m-book-1", "next pick is up! we're reading the one with the lighthouse", mine = false, sender = nina, at = t.next(0)),
            text("m-book-2", "finally, I've had it on my shelf for months", mine = false, sender = leo, at = t.next(5)),
            text("m-book-3", "same time next month?", mine = true, at = t.next(10), status = DeliveryStatus.READ),
            text("m-book-4", "works for me 📚", mine = false, sender = sam, at = t.next(8)),
        )
        write(chats, bookGroup, list, unread = false)
        chats.toggleReaction(bookGroup.id, "m-book-3", "👍", nina.handle)
        chats.toggleReaction(bookGroup.id, "m-book-3", "👍", priya.handle)
    }

    // --- Building blocks ------------------------------------------------------------------------

    /** Hands out message times a given number of minutes apart, starting at [start]. */
    private class Clock(start: Long) {
        private var at = start
        fun peek(): Long = at
        fun next(minutes: Int): Long {
            at += minutes * MINUTE
            return at
        }
    }

    private fun call(id: String, at: Long, mine: Boolean, video: Boolean, minutes: Long, missed: Boolean = false) = Message.Call(
        id = id,
        mine = mine,
        time = formatClock(at),
        createdAt = at,
        title = if (video) "FaceTime Video" else "FaceTime Audio",
        detail = if (missed) "Missed" else if (minutes == 1L) "1 min" else "$minutes mins",
        missed = missed,
        video = video,
        seconds = minutes * 60,
    )

    private fun text(
        id: String,
        body: String,
        mine: Boolean,
        at: Long,
        sender: Person? = null,
        status: DeliveryStatus? = if (mine) DeliveryStatus.READ else null,
        replyTo: ReplyPreview? = null,
        edited: Boolean = false,
    ) = Message.Text(
        id = id,
        text = body,
        mine = mine,
        senderId = sender?.handle,
        time = formatClock(at),
        createdAt = at,
        status = status,
        replyTo = replyTo,
        edited = edited,
    )

    private fun image(id: String, image: Attachment.Image, mine: Boolean, at: Long, sender: Person? = null) =
        Message.AttachmentMessage(
            id = id,
            mine = mine,
            senderId = sender?.handle,
            time = formatClock(at),
            createdAt = at,
            attachment = image,
            status = if (mine) DeliveryStatus.READ else null,
        )

    private suspend fun write(chats: ChatRepository, identity: ChatIdentity, messages: List<Message>, unread: Boolean) {
        chats.receiveMessages(
            identity = identity,
            entities = messages.map { it.toEntity(identity.id, it.createdAt) },
            chatFields = local,
            unread = unread,
        )
    }
}

/**
 * Pictures and a voice clip for the demo, drawn on the phone rather than shipped in the APK: a few
 * hundred kilobytes of photos would ride along in every install for a mode most people use once.
 */
private class DemoMedia(context: Context) {
    private val dir = File(context.filesDir, DIR)

    val sunset = Attachment.Image(uri = file("sunset.jpg").toUri().toString(), width = W, height = H)
    val lake = Attachment.Image(uri = file("lake.jpg").toUri().toString(), width = W, height = H)
    val city = Attachment.Image(uri = file("city.jpg").toUri().toString(), width = W, height = H)
    val ramen = Attachment.Image(uri = file("ramen.jpg").toUri().toString(), width = W, height = W)
    val voice: String = file("voice.wav").toUri().toString()
    val pool: String = file("pool.png").path

    private fun file(name: String) = File(dir, name)

    fun write() {
        dir.mkdirs()
        scene(file("sunset.jpg"), W, H, sky = intArrayOf(0xFF2B1B54.toInt(), 0xFFE0567A.toInt(), 0xFFFFB36B.toInt()), sun = 0xFFFFE3A3.toInt(), hills = intArrayOf(0xFF3A1F4D.toInt(), 0xFF24123A.toInt()), water = true)
        scene(file("lake.jpg"), W, H, sky = intArrayOf(0xFF7FB8E8.toInt(), 0xFFBFE0F5.toInt(), 0xFFEAF6FF.toInt()), sun = 0xFFFFFFFF.toInt(), hills = intArrayOf(0xFF5D7C9A.toInt(), 0xFF2F5B45.toInt()), water = true)
        scene(file("city.jpg"), W, H, sky = intArrayOf(0xFF0B1230.toInt(), 0xFF1E2F6B.toInt(), 0xFF5A3F8C.toInt()), sun = 0xFFF5F1D8.toInt(), hills = intArrayOf(0xFF151A33.toInt(), 0xFF0A0D1C.toInt()), water = false, city = true)
        bowl(file("ramen.jpg"))
        poolTable(file("pool.png"))
        writeVoice(file("voice.wav"))
    }

    /** Sky, a sun or moon, two ranges of hills, and optionally water reflecting the sky. */
    private fun scene(out: File, w: Int, h: Int, sky: IntArray, sun: Int, hills: IntArray, water: Boolean, city: Boolean = false) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val horizon = h * 0.62f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, horizon, sky, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

        p.shader = RadialGradient(w * 0.68f, horizon * 0.62f, w * 0.22f, intArrayOf(sun, sun and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        c.drawCircle(w * 0.68f, horizon * 0.62f, w * 0.22f, p)
        p.shader = null
        p.color = sun
        c.drawCircle(w * 0.68f, horizon * 0.62f, w * 0.07f, p)

        if (city) {
            val rnd = java.util.Random(7)
            var x = 0f
            while (x < w) {
                val bw = w * (0.05f + rnd.nextFloat() * 0.07f)
                val bh = h * (0.12f + rnd.nextFloat() * 0.3f)
                p.color = hills[rnd.nextInt(2)]
                c.drawRect(x, horizon - bh, x + bw, h.toFloat(), p)
                p.color = 0xFFFFD27A.toInt()
                var wy = horizon - bh + 14f
                while (wy < horizon - 10f) {
                    var wx = x + 8f
                    while (wx < x + bw - 12f) {
                        if (rnd.nextInt(3) == 0) c.drawRect(wx, wy, wx + 7f, wy + 10f, p)
                        wx += 16f
                    }
                    wy += 22f
                }
                x += bw + 4f
            }
        } else {
            hills.forEachIndexed { i, color ->
                p.color = color
                val path = Path()
                val base = horizon - (1 - i) * h * 0.06f
                path.moveTo(0f, h.toFloat())
                path.lineTo(0f, base)
                var x = 0f
                while (x <= w) {
                    val y = base - (sin(x / w * PI * (2.2 + i) + i) * h * (0.08 - i * 0.03)).toFloat() - h * 0.05f * (1 - i)
                    path.lineTo(x, y)
                    x += w / 40f
                }
                path.lineTo(w.toFloat(), h.toFloat())
                path.close()
                c.drawPath(path, p)
            }
        }

        if (water) {
            p.shader = LinearGradient(0f, horizon, 0f, h.toFloat(), intArrayOf(sky[2], sky[1], sky[0]), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, horizon, w.toFloat(), h.toFloat(), p)
            p.shader = null
            p.color = sun and 0x66FFFFFF
            var y = horizon + 10f
            var i = 0
            while (y < h) {
                val half = w * 0.09f * (1f - (y - horizon) / (h - horizon)) + 8f
                c.drawRect(w * 0.68f - half + (i % 3) * 6f, y, w * 0.68f + half - (i % 2) * 8f, y + 4f, p)
                y += 14f
                i++
            }
        }
        save(bmp, out)
    }

    /** A bowl of noodles, seen from above. */
    private fun bowl(out: File) {
        val bmp = Bitmap.createBitmap(W, W, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF6B4A33.toInt()
        c.drawRect(0f, 0f, W.toFloat(), W.toFloat(), p)
        val cx = W / 2f
        val r = W * 0.42f
        p.color = 0xFF1C1C1E.toInt()
        c.drawCircle(cx, cx, r, p)
        p.shader = RadialGradient(cx, cx, r * 0.86f, intArrayOf(0xFFF2C077.toInt(), 0xFFC98536.toInt()), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cx, r * 0.86f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 9f
        p.color = 0xFFFFE9B0.toInt()
        for (i in 0 until 14) {
            val path = Path()
            val y0 = cx - r * 0.5f + i * r * 0.07f
            path.moveTo(cx - r * 0.55f, y0)
            path.cubicTo(cx - r * 0.2f, y0 - 30f, cx + r * 0.1f, y0 + 30f, cx + r * 0.5f, y0)
            c.drawPath(path, p)
        }
        p.style = Paint.Style.FILL
        p.color = 0xFFFFFFFF.toInt()
        c.drawCircle(cx + r * 0.32f, cx - r * 0.3f, r * 0.17f, p)
        p.color = 0xFFF5A623.toInt()
        c.drawCircle(cx + r * 0.32f, cx - r * 0.3f, r * 0.09f, p)
        p.color = 0xFFE8B4A0.toInt()
        c.drawCircle(cx - r * 0.35f, cx + r * 0.3f, r * 0.2f, p)
        p.color = 0xFF2E7D32.toInt()
        for (i in 0 until 9) c.drawCircle(cx + r * 0.15f + (i % 3) * 18f, cx + r * 0.4f + (i / 3) * 16f, 9f, p)
        p.color = 0xFF1B2A1B.toInt()
        c.drawRect(cx - r * 0.05f, cx - r * 0.7f, cx + r * 0.2f, cx - r * 0.35f, p)
        save(bmp, out)
    }

    /** A rack of pool balls on green felt, for the 8 Ball invite's tile. */
    private fun poolTable(out: File) {
        val size = 600
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(size / 2f, size / 2f, size * 0.75f, intArrayOf(0xFF1F9D55.toInt(), 0xFF0B5A2E.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        p.shader = null
        val colors = intArrayOf(
            0xFFF6C531.toInt(), 0xFF1F4FD1.toInt(), 0xFFE03A3A.toInt(), 0xFF6A2FB5.toInt(), 0xFF111111.toInt(),
            0xFFF07F1D.toInt(), 0xFF138A45.toInt(), 0xFF8A1E2B.toInt(), 0xFFF6C531.toInt(), 0xFF1F4FD1.toInt(),
            0xFFE03A3A.toInt(), 0xFF6A2FB5.toInt(), 0xFFF07F1D.toInt(), 0xFF138A45.toInt(), 0xFF8A1E2B.toInt(),
        )
        val r = 34f
        val apexX = size * 0.5f
        val apexY = size * 0.5f
        var k = 0
        for (row in 0 until 5) {
            for (i in 0..row) {
                val x = apexX + row * r * 1.75f
                val y = apexY + (i - row / 2f) * r * 2.02f
                p.color = colors[k++]
                c.drawCircle(x, y, r, p)
                p.color = 0xFFFFFFFF.toInt()
                c.drawCircle(x - r * 0.15f, y - r * 0.15f, r * 0.42f, p)
            }
        }
        p.color = 0xFFF7F3E8.toInt()
        c.drawCircle(size * 0.18f, size * 0.5f, r, p)
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun save(bmp: Bitmap, out: File) {
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        bmp.recycle()
    }

    /** A soft hum with a speech-like swell, as 16-bit mono PCM in a WAV file. */
    private fun writeVoice(out: File) {
        val rate = 16_000
        val samples = rate * VOICE_SECONDS
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val t = i.toDouble() / rate
            val envelope = 0.5 + 0.5 * sin(2 * PI * 1.7 * t) * sin(2 * PI * 0.45 * t)
            val v = 0.18 * envelope * (sin(2 * PI * 196.0 * t) + 0.4 * sin(2 * PI * 392.0 * t))
            pcm.putShort((v * Short.MAX_VALUE).toInt().toShort())
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
        }
        FileOutputStream(out).use { it.write(header.array()); it.write(pcm.array()) }
    }

    companion object {
        const val DIR = "demo"
        const val VOICE_SECONDS = 7
        private const val W = 1080
        private const val H = 1350

        fun waveform(): List<Float> = List(40) { i -> (0.25f + 0.7f * abs(sin(i * 0.55f) * sin(i * 0.17f + 1f))) }
    }
}
