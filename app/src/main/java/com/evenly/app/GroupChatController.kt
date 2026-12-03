package com.evenly.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Native group chat surface over the same membership-scoped Supabase API as the website.
 * The host forwards lifecycle and document picker results while this controller is open.
 */
class GroupChatController(
    private val activity: Activity,
    private val api: EvenlyApi,
    private val groupId: String,
    groupName: String,
    private val onBack: () -> Unit
) {
    private data class Attachment(val path: String, val name: String, val mime: String)
    private data class Selected(val id: String, val name: String, val mime: String, val bytes: ByteArray)
    private data class Entry(val id: String, val author: String, val name: String, val body: String,
        val at: String, val deleted: Boolean, val expense: String, val attachment: Attachment?)
    private data class Cursor(val id: String, val at: String, val name: String)
    private data class Snapshot(val rows: List<Entry>, val seen: List<Cursor>, val typing: List<String>, val hasOlder: Boolean)
    private data class Draft(val body: String, val attachmentId: String?, val id: String)

    private val main = Handler(Looper.getMainLooper())
    private val jobs = Executors.newSingleThreadExecutor()
    private val initialUser = api.currentUserId().orEmpty()
    private val paper = Color.rgb(248, 247, 240)
    private val forest = Color.rgb(36, 81, 61)
    private val textInk = Color.rgb(33, 52, 42)
    private val muted = Color.rgb(82, 100, 89)
    private val pane = Color.rgb(242, 242, 230)
    private val soft = Color.rgb(229, 238, 213)
    private val white = Color.rgb(255, 254, 247)
    private val danger = Color.rgb(152, 61, 43)
    private val host = LinearLayout(activity)
    val view: View get() = host
    private val status = label("", 13, muted)
    private val typingStatus = label("", 13, muted)
    private val staged = label("", 13, forest)
    private val scroll = ScrollView(activity)
    private val thread = LinearLayout(activity)
    private val input = EditText(activity)
    private val send = tap("Send", "Send message", true)
    private val attach = tap("＋", "Attach photo or file")
    private var alive = true
    private var active = false
    private var denied = false
    private var polling = false
    private var sending = false
    private var selecting = false
    private var revision = 0
    private var failures = 0
    private var pages = 1
    private var snapshot: Snapshot? = null
    private var lastDraw: Snapshot? = null
    private var lastDrawPages = 0
    @Volatile private var readEligible = false
    private var queuedRead: String? = null
    private var markedRead: String? = null
    private var composing = false
    private var lastTyping = 0L
    private var selected: Selected? = null
    private var oldDraft: Draft? = null
    private var saving: Attachment? = null
    private var jumpNext = true
    private val pageTick = Runnable { fetch() }
    private val stopTyping = Runnable { setTyping(false) }

    init {
        host.orientation = LinearLayout.VERTICAL
        host.setBackgroundColor(paper)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            host.setOnApplyWindowInsetsListener { node, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    or android.view.WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(android.view.WindowInsets.Type.ime())
                node.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                insets
            }
        } else host.fitsSystemWindows = true
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        header.addView(tap("‹", "Back to group").apply { setOnClickListener { onBack() } }, size(48, 48))
        val names = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), 0, dp(4), 0)
            addView(label(groupName.ifBlank { "Group chat" }, 20, forest, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(label("PRIVATE GROUP CHAT", 10, muted, true).apply { letterSpacing = .09f })
        }
        header.addView(names, LinearLayout.LayoutParams(0, dp(54), 1f))
        val menu = tap("⋯", "Chat options")
        header.addView(menu, size(48, 48))
        menu.setOnClickListener {
            val popup = PopupMenu(activity, menu)
            popup.menu.add("Refresh")
            popup.menu.add("Clear chat for me")
            popup.setOnMenuItemClickListener {
                when (it.title.toString()) {
                    "Refresh" -> { denied = false; fetch() }
                    else -> confirm("Clear chat for me?", "Earlier messages will disappear only for you. The group will still see them.") {
                        mutation { api.chatClear(groupId) }
                    }
                }
                true
            }
            popup.show()
        }
        host.addView(header)
        scroll.apply {
            setFillViewport(true)
            isVerticalScrollBarEnabled = false
            setBackgroundColor(pane)
            setOnScrollChangeListener { _, _, _, _, _ -> maybeRead() }
        }
        thread.orientation = LinearLayout.VERTICAL
        thread.setPadding(dp(12), dp(10), dp(12), dp(10))
        scroll.addView(thread, ViewGroup.LayoutParams(-1, -2))
        host.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        host.addView(status.apply { setPadding(dp(13), dp(5), dp(13), dp(3)); visibility = View.GONE })
        host.addView(typingStatus.apply { setPadding(dp(13), dp(5), dp(13), 0); visibility = View.GONE })
        host.addView(staged.apply {
            setPadding(dp(13), dp(6), dp(13), 0)
            visibility = View.GONE
            setOnClickListener { if (!sending) { selected = null; drawStaged() } }
        })
        val bar = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(7), dp(6), dp(8)) }
        bar.addView(attach, size(48, 48))
        attach.setOnClickListener { pickAttachment() }
        input.apply {
            setTextColor(textInk); setHintTextColor(muted); textSize = 16f
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = round(white, 19, soft)
            hint = "Write a message"
            minLines = 1; maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_NONE
            filters = arrayOf(InputFilter.LengthFilter(2000))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    updateSend()
                    main.removeCallbacks(stopTyping)
                    if (!s.isNullOrBlank() && active && !sending) {
                        setTyping(true)
                        main.postDelayed(stopTyping, 3600)
                    } else setTyping(false)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(7) })
        bar.addView(send, size(65, 48))
        send.setOnClickListener { sendDraft() }
        host.addView(bar)
        drawMessages()
        updateSend()
    }

    fun resume() {
        if (!alive || active) return
        active = true
        host.requestApplyInsets()
        if (!denied) fetch() else updateSend()
    }

    fun pause() {
        if (!alive) return
        active = false
        readEligible = false
        main.removeCallbacks(pageTick)
        main.removeCallbacks(stopTyping)
        setTyping(false)
    }

    fun destroy() {
        if (!alive) return
        pause()
        alive = false
        main.removeCallbacksAndMessages(null)
        jobs.shutdown()
        selected = null
        saving = null
    }

    @Suppress("DEPRECATION")
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != OPEN_FILE && requestCode != SAVE_FILE) return false
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri?.scheme != "content") {
            if (requestCode == SAVE_FILE) saving = null
            return true
        }
        if (requestCode == OPEN_FILE) {
            if (!alive || sending || selecting) return true
            selecting = true
            updateSend()
            notice("Reading attachment…")
            work({ readSelection(uri) }) {
                selecting = false
                if (it.isSuccess) { selected = it.getOrNull(); notice("") }
                else notice(it.exceptionOrNull()?.message ?: "Could not read this file.", true)
                drawStaged()
            }
        } else {
            val item = saving.also { saving = null } ?: return true
            notice("Saving attachment…")
            work({
                val bytes = api.chatAttachmentDownload(groupId, item.path, item.mime)
                activity.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                    ?: error("Could not save this file.")
            }) {
                notice(if (it.isSuccess) "Attachment saved." else it.exceptionOrNull()?.message ?: "Save failed.", !it.isSuccess)
            }
        }
        return true
    }

    private fun fetch() {
        if (!alive || !active || polling || denied) return
        main.removeCallbacks(pageTick)
        polling = true
        val token = revision
        val numberOfPages = pages
        work({
            val rows = LinkedHashMap<String, Entry>()
            var oldest: Entry? = null
            var hasOlder = true
            repeat(numberOfPages) {
                if (!hasOlder) return@repeat
                val messages = api.chatMessages(groupId, oldest?.at, oldest?.id)
                val page = objects(messages).map(::message)
                page.forEach { rows[it.id] = it }
                oldest = page.firstOrNull()
                hasOlder = page.size == 35
            }
            val state = api.chatStatus(groupId)
            val cursors = objects(state.optJSONArray("readers")).filter { it.optString("user_id") != initialUser }
                .map { Cursor(it.optString("message_id"), it.optString("message_at"), it.optString("name", "Member")) }
            val typists = objects(state.optJSONArray("typing")).filter { it.optString("user_id") != initialUser }
                .map { it.optString("name", "A member") }.distinct()
            Snapshot(rows.values.sortedWith(compareBy({ sortTime(it.at) }, { it.id })), cursors, typists, hasOlder)
        }) {
            polling = false
            if (token != revision) { fetch(); return@work }
            it.onSuccess { fresh ->
                failures = 0
                snapshot = fresh
                if (!sending && !selecting && status.tag == "offline") notice("")
                drawMessages()
                typingStatus.text = when (fresh.typing.size) {
                    0 -> ""
                    1 -> "${fresh.typing.first()} is typing…"
                    else -> "${fresh.typing.take(2).joinToString(" and ")} are typing…"
                }
                typingStatus.visibility = if (fresh.typing.isEmpty()) View.GONE else View.VISIBLE
            }.onFailure { e ->
                failures++
                denied = (e as? EvenlyApi.ApiException)?.status in setOf(401, 403, 404)
                notice(if (denied) "You no longer have access to this chat. Go back and sign in again if needed."
                    else e.message ?: "Unable to refresh chat.", true)
                if (!denied) status.tag = "offline" else {
                    snapshot = Snapshot(emptyList(), emptyList(), emptyList(), false)
                    selected = null
                    saving = null
                    input.setText("")
                    drawStaged()
                    drawMessages()
                }
                typingStatus.visibility = View.GONE
                updateSend()
            }
            if (active && !denied) main.postDelayed(pageTick, if (failures > 0) 12000L else 2700L)
        }
    }

    private fun message(j: JSONObject): Entry {
        val file = j.optJSONObject("attachment")?.let {
            Attachment(it.optString("path"), it.optString("name", "Attachment"), it.optString("type"))
        }?.takeIf { it.mime in EvenlyApi.CHAT_FILE_TYPES }
        return Entry(j.optString("id"), j.optString("author_id"), j.optString("author_name", "Member"),
            j.optString("body"), j.optString("created_at"), j.optBoolean("deleted_for_everyone"),
            if (j.isNull("expense_title")) "" else j.optString("expense_title"), file)
    }

    private fun drawMessages() {
        val current = snapshot
        if (lastDrawPages == pages && lastDraw?.rows == current?.rows && lastDraw?.seen == current?.seen &&
            lastDraw?.hasOlder == current?.hasOlder) { maybeRead(); return }
        lastDraw = current
        lastDrawPages = pages
        val oldY = scroll.scrollY
        var anchor: String? = null
        var offset = 0
        val previousTail = thread.getChildAt(thread.childCount - 1)?.tag as? String
        val stick = jumpNext || (nearEnd() && (current?.rows?.lastOrNull()?.id != previousTail))
        for (i in 0 until thread.childCount) {
            val item = thread.getChildAt(i)
            if (item.bottom >= oldY && item.tag is String) {
                anchor = item.tag as String
                offset = item.top - oldY
                break
            }
        }
        thread.removeAllViews()
        val rows = current?.rows.orEmpty()
        if (rows.isEmpty()) {
            val caption = if (current == null) "Loading messages…" else "No messages yet. Start the conversation."
            thread.addView(label(caption, 15, muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(40), 0, 0) })
        } else {
            if (current?.hasOlder == true && pages < 4) {
                thread.addView(tap("Earlier messages", "Load earlier messages").apply {
                    setOnClickListener { pages++; revision++; fetch() }
                })
            }
            var day = ""
            rows.forEach { row ->
                val date = time(row.at, "d MMM yyyy")
                if (date != day) {
                    day = date
                    thread.addView(label(day, 12, muted).apply {
                        gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(5))
                    })
                }
                thread.addView(bubble(row, current?.seen.orEmpty()))
            }
        }
        jumpNext = false
        scroll.post {
            if (!alive) return@post
            if (stick) scroll.scrollTo(0, (thread.height - scroll.height).coerceAtLeast(0))
            else {
                val restored = (0 until thread.childCount).map { thread.getChildAt(it) }.firstOrNull { it.tag == anchor && anchor != null }
                scroll.scrollTo(0, if (restored != null) (restored.top - offset).coerceAtLeast(0) else oldY)
            }
            maybeRead()
        }
    }

    private fun bubble(row: Entry, readers: List<Cursor>): View {
        val own = row.author == initialUser
        val outer = LinearLayout(activity).apply {
            gravity = if (own) Gravity.END else Gravity.START
            tag = row.id
            setPadding(0, dp(4), 0, dp(4))
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val width = (activity.resources.displayMetrics.widthPixels * .76).toInt().coerceAtLeast(dp(170))
            layoutParams = LinearLayout.LayoutParams(width, -2)
            background = round(if (own) soft else white, 17, null)
            setPadding(dp(13), dp(9), dp(13), dp(7))
        }
        if (!own) content.addView(label(row.name, 13, forest, true))
        if (row.deleted) {
            content.addView(label("This message was deleted", 14, muted).apply { setTypeface(typeface, Typeface.ITALIC) })
        } else {
            if (row.expense.isNotBlank()) content.addView(label("Expense · ${row.expense}", 13, muted, true))
            if (row.body.isNotBlank()) content.addView(label(row.body, 16, textInk))
            row.attachment?.let { file ->
                content.addView(tap("Save ${file.name}", "Save attachment ${file.name}").apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setOnClickListener { saveAttachment(file) }
                })
            }
        }
        val meta = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        val whenText = time(row.at, "h:mm a")
        meta.addView(label(whenText, 11, muted))
        if (own && !row.deleted) {
            val seen = readers.filter { sortTime(it.at) > sortTime(row.at)
                || (sortTime(it.at) == sortTime(row.at) && it.id >= row.id) }
            val receipt = label(if (seen.isEmpty()) " · Sent" else " · Seen ${seen.size}", 11, forest, true)
            if (seen.isNotEmpty()) receipt.setOnClickListener {
                AlertDialog.Builder(activity).setTitle("Seen by")
                    .setMessage(seen.map { it.name }.distinct().joinToString("\n")).setPositiveButton("Done", null).show()
            }
            meta.addView(receipt)
        }
        val more = tap("⋯", "Message options")
        meta.addView(more, size(40, 42))
        more.setOnClickListener {
            val options = PopupMenu(activity, more)
            options.menu.add("Delete for me")
            if (own && !row.deleted) options.menu.add("Delete for everyone")
            options.setOnMenuItemClickListener {
                val all = it.title == "Delete for everyone"
                confirm(if (all) "Delete for everyone?" else "Delete for me?",
                    if (all) "The group will see that this message was deleted. Previously saved files can’t be recalled."
                    else "This message will disappear only from your view.") {
                    mutation { api.chatDelete(groupId, row.id, all) }
                }
                true
            }
            options.show()
        }
        content.addView(meta)
        outer.addView(content)
        return outer
    }

    private fun mutation(block: () -> Unit) {
        if (denied) return
        notice("Updating chat…")
        work(block) {
            if (it.isSuccess) { revision++; notice(""); fetch() }
            else notice(it.exceptionOrNull()?.message ?: "This change could not be saved.", true)
        }
    }

    private fun sendDraft() {
        val value = input.text.toString()
        val clean = value.trim()
        val file = selected
        if (!alive || sending || selecting || denied || (clean.isBlank() && file == null)) return
        val prior = oldDraft
        val draft = if (prior != null && prior.body == clean && prior.attachmentId == file?.id) prior
            else Draft(clean, file?.id, UUID.randomUUID().toString())
        oldDraft = draft
        sending = true
        updateSend()
        setTyping(false)
        notice(if (file == null) "Sending…" else "Uploading attachment…")
        work({
            if (file != null) api.chatAttachmentUpload(groupId, file.id, file.name, file.mime, file.bytes)
            api.chatSend(groupId, draft.id, draft.body, draft.attachmentId)
        }) {
            sending = false
            if (it.isSuccess) {
                if (value == input.text.toString()) input.setText("")
                if (selected?.id == file?.id) selected = null
                oldDraft = null
                revision++
                jumpNext = true
                notice("")
                fetch()
            } else notice(it.exceptionOrNull()?.message ?: "Couldn’t send. Your draft is still here.", true)
            drawStaged()
        }
    }

    private fun maybeRead() {
        readEligible = alive && active && host.hasWindowFocus() && nearEnd() && !denied
        if (!readEligible) return
        val latest = snapshot?.rows?.lastOrNull()?.id ?: return
        if (latest == markedRead || queuedRead != null) return
        queuedRead = latest
        work({ if (readEligible) { api.chatRead(groupId, latest); true } else false }) {
            queuedRead = null
            if (it.getOrNull() == true) markedRead = latest
        }
    }

    private fun setTyping(want: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (want && (!active || denied || (composing && now - lastTyping < 2900))) return
        if (!want && !composing) return
        composing = want
        lastTyping = now
        work({ api.chatTyping(groupId, want) }) {}
    }

    @Suppress("DEPRECATION")
    private fun pickAttachment() {
        if (sending || selecting || denied) return
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, EvenlyApi.CHAT_FILE_TYPES.toTypedArray())
            }, OPEN_FILE)
        } catch (_: Exception) { notice("No file picker is available on this device.", true) }
    }

    @Suppress("DEPRECATION")
    private fun saveAttachment(file: Attachment) {
        saving = file
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = file.mime
                putExtra(Intent.EXTRA_TITLE, file.name.replace(Regex("[/\\\\]"), "_"))
            }, SAVE_FILE)
        } catch (_: Exception) { saving = null; notice("No file picker is available on this device.", true) }
    }

    private fun readSelection(uri: Uri): Selected {
        val resolver = activity.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }?.replace(Regex("[/\\\\]"), "_")?.take(100)?.ifBlank { null } ?: error("This attachment has no filename.")
        val mime = resolver.getType(uri)?.takeIf { it in EvenlyApi.CHAT_FILE_TYPES } ?: when (name.substringAfterLast('.').lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "pdf" -> "application/pdf"
            "txt" -> "text/plain"; "csv" -> "text/csv"; else -> error("Use a photo, PDF, TXT, or CSV file.")
        }
        val bytes = resolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (out.size()+count > EvenlyApi.CHAT_FILE_LIMIT) error("Attachments can be up to 2 MB.")
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: error("Android could not read this attachment.")
        require(bytes.isNotEmpty()) { "This attachment is empty." }
        return Selected(UUID.randomUUID().toString(), name, mime, bytes)
    }

    private fun drawStaged() {
        val file = selected
        staged.visibility = if (file == null) View.GONE else View.VISIBLE
        staged.text = if (file == null) "" else "Attached: ${file.name} · Tap to remove"
        updateSend()
    }
    private fun updateSend() {
        send.isEnabled = !sending && !selecting && !denied && (input.text.isNotBlank() || selected != null)
        send.alpha = if (send.isEnabled) 1f else .5f
        attach.isEnabled = !sending && !selecting && !denied
    }
    private fun nearEnd(): Boolean = scroll.scrollY + scroll.height >= thread.height - dp(45)
    private fun notice(message: String, isError: Boolean = false) {
        status.text = message.take(220)
        status.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        status.setTextColor(if (isError) danger else muted)
        status.tag = null
    }
    private fun confirm(title: String, message: String, proceed: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(message)
            .setNegativeButton("Cancel", null).setPositiveButton("Confirm") { _, _ -> if (alive) proceed() }.show()
    }
    private fun <T> work(call: () -> T, done: (Result<T>) -> Unit) {
        if (!alive || jobs.isShutdown) return
        jobs.execute {
            val result = runCatching {
                if (api.currentUserId() != initialUser || initialUser.isBlank()) error("Sign in to continue.")
                call()
            }
            main.post { if (alive) done(result) }
        }
    }
    private fun objects(value: JSONArray?): List<JSONObject> = if (value == null) emptyList() else
        (0 until value.length()).mapNotNull(value::optJSONObject)
    private fun sortTime(value: String): Instant = runCatching { OffsetDateTime.parse(value).toInstant() }.getOrDefault(Instant.EPOCH)
    private fun time(value: String, pattern: String): String = runCatching {
        DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault()).format(OffsetDateTime.parse(value).toInstant())
    }.getOrDefault("")
    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(activity).apply { text = value; textSize = size.toFloat(); setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD }
    private fun tap(value: String, action: String, primary: Boolean = false) = label(value, 14, if (primary) Color.WHITE else forest, true).apply {
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        contentDescription = action
        minHeight = dp(45)
        setPadding(dp(7), 0, dp(7), 0)
        background = round(if (primary) forest else soft, 14, null)
    }
    private fun round(color: Int, radius: Int, stroke: Int?) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density + .5f).toInt()
    private fun size(w: Int, h: Int) = LinearLayout.LayoutParams(dp(w), dp(h))

    companion object {
        private const val OPEN_FILE = 3712
        private const val SAVE_FILE = 3713
    }
}
