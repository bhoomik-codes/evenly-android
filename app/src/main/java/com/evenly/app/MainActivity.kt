package com.evenly.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native Android client. The website and this activity both read and write the same remote ledger. */
class MainActivity : Activity() {
    private val paper = Color.rgb(248, 247, 240)
    private val sheet = Color.rgb(255, 254, 248)
    private val forest = Color.rgb(36, 81, 61)
    private val ink = Color.rgb(31, 45, 38)
    private val muted = Color.rgb(77, 94, 83)
    private val lime = Color.rgb(226, 239, 140)
    private val edge = Color.rgb(219, 225, 208)
    private val wash = Color.rgb(236, 240, 218)
    private val rust = Color.rgb(146, 67, 48)
    private val site = "https://evenly-expenses.onrender.com/"
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var api: EvenlyApi
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var banner: TextView
    private lateinit var progress: ProgressBar
    private var unreadByGroup: Map<String, Int> = emptyMap()
    private var groupChat: GroupChatController? = null
    private var currentDialog: AlertDialog? = null
    private var active = false
    private var busy = false
    private var archived = false
    private var activeGroup: String? = null
    private var groups = JSONArray()
    private var group: JSONObject? = null
    private var groupTab = "Expenses"
    private var activityItems: JSONArray? = null
    private var authEmail = ""
    private var pendingInvite: String? = null
    private var reviewingAppLink: String? = null
    private var offlineWarningShown = false
    private var hasHomeSnapshot = false
    private var snapshotOwner: String? = null
    private var requestSerial = 0
    private val groupKinds = listOf("Trip", "Home", "Couple", "Friends", "Other")
    private val currencies = listOf("INR","USD","EUR","GBP","JPY","CAD","AUD","SGD","AED","NZD","CHF","CNY","KRW","THB","IDR","PHP","MYR","VND","BRL","MXN")
    private val categories = listOf("Food","Transport","Stay","Shopping","Bills","Entertainment","Other")
    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val pulse = object : Runnable {
        override fun run() {
            if (!active) return
            if (groupChat == null && ::api.isInitialized && api.hasSession() && !busy && currentDialog?.isShowing != true) refresh(quiet = true)
            handler.postDelayed(this, 18_000)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        api = EvenlyApi(this)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        pendingInvite = if (state == null) appLinkCode(intent)
                        else InviteQr.parse(state.getString("pendingInvite").orEmpty())
        if (api.hasSession()) {
            snapshotOwner=api.currentUserId()
            activeGroup=state?.getString("group")?.takeIf(uuid::matches)
            groupTab=state?.getString("tab")?.takeIf { it in listOf("Expenses","Balances","Members","Activity") }?:"Expenses"
            archived=state?.getBoolean("archived")?:false
        }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingInvite",pendingInvite ?: reviewingAppLink)
        outState.putString("group",activeGroup);outState.putString("tab",groupTab);outState.putBoolean("archived",archived)
    }

    override fun onResume() {
        super.onResume()
        active = true
        if (!showPendingAppLink()) {
            if (groupChat != null) groupChat?.resume()
            else if (::api.isInitialized && api.hasSession() && !busy && currentDialog?.isShowing != true) refresh(quiet = hasHomeSnapshot)
        }
        handler.removeCallbacks(pulse)
        handler.postDelayed(pulse, 18_000)
    }

    override fun onPause() {
        active = false
        groupChat?.pause()
        handler.removeCallbacks(pulse)
        super.onPause()
    }

    override fun onDestroy() {
        groupChat?.destroy()
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("The framework callback bridges the private invite scanner.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (groupChat?.onActivityResult(requestCode, resultCode, data) == true) return
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == InviteQr.scanRequest && resultCode == RESULT_OK) {
            val invite = InviteQr.parse(data?.getStringExtra(InviteQr.resultCode).orEmpty())
            val paste = data?.getBooleanExtra(InviteQr.resultPaste, false) == true
            if (api.hasSession() && (invite != null || paste)) showJoin(invite.orEmpty(), scanned = invite != null)
        }
    }

    private fun appLinkCode(inbound: Intent?): String? =
        if (inbound?.action == Intent.ACTION_VIEW) InviteQr.parseAppLink(inbound.dataString.orEmpty()) else null

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val code = appLinkCode(intent) ?: return
        pendingInvite = code
        if (!api.hasSession()) render(keepScroll = true)
        else showPendingAppLink()
    }

    private fun showPendingAppLink(): Boolean {
        val invite = pendingInvite ?: return false
        if (!active || busy || !api.hasSession() || isFinishing || isDestroyed ||
            currentDialog?.isShowing == true) return false
        if (groupChat != null) {
            groupChat?.destroy()
            groupChat = null
            render(keepScroll = true)
        }
        pendingInvite = null
        reviewingAppLink = invite
        showJoin(invite, scanned = true)
        return true
    }

    @Deprecated("Legacy Activity callback, still supported with the system compatibility bridge")
    override fun onBackPressed() {
        when {
            groupChat != null -> closeGroupChat()
            activeGroup != null -> showHome()
            else -> super.onBackPressed()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun chrome(shapeColor: Int, radius: Int = 16, outline: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(shapeColor)
            if (outline != null) setStroke(dp(1), outline)
        }

    private fun pressSurface(background: Int, radius: Int, outline: Int? = null): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(0x22035237), chrome(background, radius, outline), chrome(Color.WHITE, radius))

    private fun column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun all(view: View) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
        view.layoutParams = it
    }
    private fun place(parent: LinearLayout, view: View, gap: Int = 0) {
        val lp = all(view)
        lp.topMargin = dp(gap)
        parent.addView(view, lp)
    }
    private fun weighted(parent: LinearLayout, view: View, gap: Int = 0) {
        parent.addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(gap) })
    }
    private fun label(text: String, size: Float, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); includeFontPadding = false
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
    }
    private fun eyebrow(parent: LinearLayout, text: String, gap: Int = 0, color: Int = muted) {
        place(parent, label(text, 11f, color, true).apply { letterSpacing = .16f }, gap)
    }
    private fun heading(parent: LinearLayout, text: String, size: Float = 34f, gap: Int = 4, color: Int = ink) {
        place(parent, label(text, size, color).apply {
            typeface = Typeface.create("serif", Typeface.NORMAL)
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, gap)
    }
    private fun action(text: String, mode: Int = 0, click: () -> Unit) = android.widget.Button(this).apply {
        this.text = text; textSize = 14f; setTextColor(if (mode == 1) Color.WHITE else forest)
        isAllCaps = false; includeFontPadding = true; setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(48); minHeight = dp(48); minimumWidth = 0
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = when (mode) { 1 -> pressSurface(forest, 12); 2 -> pressSurface(lime, 12); else -> pressSurface(sheet, 12, edge) }
        setOnClickListener { click() }
    }
    private fun card(color: Int = sheet): LinearLayout = column().apply {
        background = chrome(color, 18, if (color == sheet) edge else null)
        setPadding(dp(16), dp(15), dp(16), dp(15))
    }
    private fun bottomSpacer(parent: LinearLayout) = place(parent, View(this).apply { minimumHeight = dp(9) }, 8)
    private fun javaList(array: JSONArray): List<JSONObject> = (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    private fun string(o: JSONObject, key: String, fallback: String = ""): String = if (o.isNull(key)) fallback else o.optString(key, fallback)
    private fun displayName(): String = (api.currentDisplayName()?.trim().orEmpty().ifBlank { api.currentEmail()?.substringBefore('@')?.trim().orEmpty() }.ifBlank { "Member" }).take(60)
    private fun notify(text: String, error: Boolean = false) {
        if (!::banner.isInitialized) return
        banner.text = text
        banner.setTextColor(if (error) rust else forest)
        banner.background = chrome(if (error) 0xfffaeee9.toInt() else wash, 12)
        banner.visibility = View.VISIBLE
    }
    private fun setWorking(value: Boolean) {
        busy = value
        if (::progress.isInitialized) progress.visibility = if (value) View.VISIBLE else View.INVISIBLE
        currentDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !value
    }
    private fun <T> task(quiet: Boolean = false, block: () -> T, done: (T) -> Unit, failed: ((String) -> Unit)? = null) {
        if (busy || isFinishing || isDestroyed) return
        val generation = ++requestSerial
        setWorking(true)
        if (!quiet && ::banner.isInitialized) banner.visibility = View.GONE
        worker.execute {
            val result = runCatching { block() }
            handler.post {
                if (isDestroyed || generation != requestSerial) return@post
                setWorking(false)
                result.fold(
                    onSuccess = { data -> offlineWarningShown = false; done(data) },
                    onFailure = { error ->
                        val message = error.message?.take(240)?.ifBlank { null } ?: "Something went wrong. Check your connection and try again."
                        if (!api.hasSession() && snapshotOwner != null) {
                            currentDialog?.dismiss(); resetPrivateState(); render(); notify("Your session ended. Sign in again.", true)
                        } else if (quiet && activeGroup != null && error is EvenlyApi.ApiException && (error.code=="42501" || error.status==404)) {
                            val id=activeGroup
                            val left=javaList(groups).filterNot { it.optString("id")==id }
                            groups=JSONArray(left);activeGroup=null;group=null;activityItems=null;groupTab="Expenses"
                            render();notify("This group is no longer available.",true)
                        } else if (failed != null) failed(message)
                        else if (!quiet || !offlineWarningShown) {
                            offlineWarningShown = true
                            notify(if (quiet) "Couldn’t sync. You may be seeing older totals. Tap Refresh to retry." else message, true)
                        }
                    }
                )
                showPendingAppLink()
            }
        }
    }

    private fun openGroupChat(id: String, name: String) {
        if (busy || !uuid.matches(id) || !api.hasSession() || groupChat != null) return
        val chat = GroupChatController(this, api, id, name, ::closeGroupChat)
        groupChat = chat
        setContentView(chat.view)
        chat.view.requestApplyInsets()
        if (active) chat.resume()
    }

    private fun closeGroupChat() {
        val chat = groupChat ?: return
        groupChat = null
        chat.destroy()
        if (!api.hasSession()) resetPrivateState()
        render(keepScroll = true)
        if (api.hasSession()) refresh(quiet = true)
    }

    private fun render(keepScroll: Boolean = false) {
        if (groupChat != null) return
        val oldOffset = if (keepScroll && ::scroll.isInitialized) scroll.scrollY else 0
        root = column().apply { setBackgroundColor(paper) }
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom,keyboard.bottom))
            insets
        }
        window.statusBarColor = paper
        window.navigationBarColor = paper
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(forest)
            visibility = if (busy) View.VISIBLE else View.INVISIBLE
            contentDescription = "Synchronizing with Evenly"
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        val surface = FrameLayout(this)
        scroll = ScrollView(this).apply { isFillViewport = false; clipToPadding = false; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        body = column().apply { setPadding(dp(19), dp(15), dp(19), dp(28)) }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        surface.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        root.addView(surface, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()
        brand()
        banner = label("", 14f).apply {
            setPadding(dp(13), dp(10), dp(13), dp(10)); visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        place(body, banner, 9)
        when {
            !api.hasSession() -> renderAuth()
            activeGroup != null -> renderGroup()
            else -> renderHome()
        }
        bottomSpacer(body)
        if (oldOffset != 0) scroll.post { scroll.scrollTo(0, oldOffset) }
    }

    private fun brand() {
        val header = row()
        val mark = label("≋", 25f, lime, true).apply {
            background = chrome(forest, 9); gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(mark, LinearLayout.LayoutParams(dp(37), dp(37)))
        val word = label("evenly.", 25f, forest, true).apply { setPadding(dp(9), 0, 0, 0) }
        header.addView(word,LinearLayout.LayoutParams(0, -2,1f))
        if (api.hasSession()) {
            if (activeGroup != null) header.addView(action("All groups") { showHome() })
            else header.addView(action("Sign out") { signOutDialog() })
        } else header.addView(label("ANDROID", 10f, muted, true).apply { letterSpacing = .16f })
        place(body, header)
    }

    private fun entryField(parent: LinearLayout, name: String, type: Int, value: String = "", max: Int = 120, gap: Int = 13): EditText {
        val title = label(name, 13f, ink, true)
        val edit = EditText(this).apply {
            hint = name; id = View.generateViewId(); inputType = type; setSingleLine(true); setText(value)
            textSize = 16f; setTextColor(ink); setHintTextColor(muted); background = chrome(sheet, 11, edge)
            minHeight = dp(47); setPadding(dp(11), dp(8), dp(11), dp(8)); filters = arrayOf(InputFilter.LengthFilter(max))
        }
        title.labelFor = edit.id
        place(parent, title, gap); place(parent, edit, 4)
        return edit
    }
    private fun option(parent: LinearLayout, name: String, choices: List<String>, selected: Int = 0): Spinner {
        val title = label("$name ▾", 13f, ink, true)
        val picker = Spinner(this).apply {
            id = View.generateViewId(); prompt = name
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, choices)
            minimumHeight = dp(48); background = chrome(sheet, 11, edge)
            setPadding(dp(8), 0, dp(8), 0)
            setSelection(selected.coerceIn(0, maxOf(0, choices.lastIndex)))
        }
        title.labelFor = picker.id
        place(parent,title, 13); place(parent,picker,4)
        return picker
    }
    private fun renderAuth() {
        eyebrow(body, "THE SHARED LEDGER", 29)
        heading(body, "Good times.\nFair shares.", 42f, 5)
        place(body, label("Split the bill, not the friendship. Sign in with the same account you use on the Evenly website.", 16f, muted), 10)
        if (pendingInvite != null) place(body,label("A group invite is ready once you sign in.",14f,forest,true),13)
        val form = card()
        val mail = entryField(form,"Email address",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,authEmail,254,3)
        val secret = entryField(form,"Password",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,max=256)
        mail.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS)
        secret.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        place(form,action("Sign in",1) {
            val email=mail.text.toString().trim()
            val password=secret.text.toString()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) { mail.error = "Enter a valid email address.";return@action }
            if (password.isBlank()) { secret.error = "Enter your password.";return@action }
            authEmail=email
            task(block={api.signIn(email,password)},done={entered()})
        },15)
        place(body,form,19)
        val links=row()
        weighted(links,action("Create account") { browserAuth(false) })
        weighted(links,action("Forgot password?") { browserAuth(true) },8)
        place(body,links,11)
        place(body,label("Signup and password recovery open the Evenly website.",12f,muted),9)
        place(body,label("One account • One ledger • Web and Android",12f,muted,true),13)
    }

    private fun browserAuth(recovery:Boolean) {
        if(busy)return
        val instructions=if(recovery) "On Evenly web, select Sign in and then Forgot password?. Reset in that browser and return to the app to sign in." else "On Evenly web, select Get started free. Verify your email there, then sign into Android with that same account."
        AlertDialog.Builder(this).setTitle(if(recovery)"Reset your password" else "Create your Evenly account").setMessage(instructions)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Open Evenly web") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(site))) }
                catch(_:android.content.ActivityNotFoundException) { notify("No browser found. Visit evenly-expenses.onrender.com to continue.",true) }
            }.show()
    }

    private fun entered() {
        resetPrivateState()
        snapshotOwner = api.currentUserId()
        render()
        if(!showPendingAppLink()) refresh()
    }
    private fun resetPrivateState() {
        unreadByGroup = emptyMap()
        activeGroup=null;group=null;groups=JSONArray();activityItems=null;hasHomeSnapshot=false;archived=false
        snapshotOwner=null;groupTab="Expenses"
    }
    private fun signOutDialog() = showForm("Sign out?","This only signs you out on this Android device.","Sign out") { _, _, submit, dialog ->
        submit.isEnabled=false
        task(block={ api.signOut() },done={ dialog.dismiss(); resetPrivateState();render() },failed={ error ->
            dialog.dismiss();if(!api.hasSession()){resetPrivateState();render()};notify(error,true)
        })
    }

    private fun renderHome() {
        val controls = row()
        weighted(controls, action("New group", 1){ showNewGroup() })
        weighted(controls, action("Join / scan QR"){ showJoin(pendingInvite.orEmpty()) },8)
        place(body,controls,16)
        eyebrow(body,"YOUR SHARED EXPENSES",21)
        heading(body,"Overview.",40f)
        val summary = javaList(groups).groupBy { it.optString("currency","INR") }
        val hero = card(forest)
        eyebrow(hero,"BALANCES BY CURRENCY",0,lime)
        if (summary.isEmpty()) place(hero,label(if(hasHomeSnapshot) "No shared balances yet." else "Loading balances…",20f,Color.WHITE,true),6)
        for ((currency, list) in summary) {
            val owed=list.sumOf { maxOf(0L,it.optLong("balance")) }
            val owe=list.sumOf { maxOf(0L,-it.optLong("balance")) }
            eyebrow(hero,currency,10,lime)
            for((status,total) in listOf("You are owed" to owed,"You owe" to owe)){
                val line=row()
                line.addView(label(status,13f,lime,true),LinearLayout.LayoutParams(0,-2,1f))
                line.addView(label(LedgerMath.money(total,currency),19f,Color.WHITE,true))
                place(hero,line,8)
            }
        }
        place(body,hero,13)
        val listHead = row()
        val title=label(if(archived) "Archived groups" else "Your groups",21f,ink,true)
        listHead.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        listHead.addView(action("Refresh"){refresh()})
        place(body,listHead,22)
        val segment = row()
        weighted(segment,action("Active",if(!archived) 2 else 0){archived=false;render()})
        weighted(segment,action("Archived",if(archived) 2 else 0){archived=true;render()},8)
        place(body,segment,8)
        val visible=javaList(groups).filter { it.optBoolean("archived")==archived }
        if(visible.isEmpty()){
            val empty=card()
            eyebrow(empty,"YOUR GROUPS")
            place(empty,label(if(!hasHomeSnapshot) "Waiting for Evenly…" else if(archived) "No archived groups" else "No active groups yet",18f,ink,true),7)
            place(empty,label(if(archived) "Groups you archive on the web or app appear here." else "Create a group for a trip, a meal, or a shared home.",14f,muted),7)
            place(body,empty,9)
        }
        for (item in visible) {
            val id=item.optString("id")
            val titleText=item.optString("name","Group")
            val type=item.optString("kind","Friends")
            val cur=item.optString("currency","INR")
            val amount=item.optLong("balance")
            val line=row().apply {
                setPadding(dp(13),dp(13),dp(13),dp(13)); minimumHeight=dp(75)
                background=pressSurface(sheet,15,edge);isClickable=true;isFocusable=true
                contentDescription="$titleText, $type, ${item.optInt("member_count")} members, ${LedgerMath.money(abs(amount),cur)} "+(if(amount<0) "owed by you" else if(amount>0) "owed to you" else "settled")
                setOnClickListener { openGroup(id) }
            }
            val badge=label(type.firstOrNull()?.toString().orEmpty().ifBlank{"G"},15f,forest,true).apply { gravity=Gravity.CENTER;background=chrome(wash,11);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            line.addView(badge,LinearLayout.LayoutParams(dp(38),dp(38)))
            val copy=column().apply{setPadding(dp(10),0,dp(7),0)}
            val unread = unreadByGroup[id] ?: 0
            place(copy,label(titleText,16f,ink,true))
            place(copy,label("$type · ${item.optInt("member_count")} members",12f,muted),4)
            if (unread > 0) {
                val count = if (unread > 99) "99+" else unread.toString()
                place(copy,label("$count unread",12f,forest,true),3)
                line.contentDescription = "${line.contentDescription}, $count unread messages"
            }
            line.addView(copy,LinearLayout.LayoutParams(0,-2,1f))
            line.addView(label(if(amount==0L) "Settled" else LedgerMath.money(abs(amount),cur),14f,if(amount<0) rust else forest,true))
            place(body,line,8)
        }
    }

    private fun showHome() {
        if (busy) return
        activeGroup=null;group=null;activityItems=null;groupTab="Expenses";render();refresh(quiet=hasHomeSnapshot)
    }
    private fun openGroup(id: String) {
        if (!uuid.matches(id) || busy) return
        if (id != activeGroup) { activeGroup=id;group=null;groupTab="Expenses";activityItems=null }
        render()
        refresh()
    }
    private fun refresh(quiet: Boolean = false) {
        if (!api.hasSession() || busy) return
        val id=activeGroup
        val wantActivity = groupTab=="Activity"
        val oldUnread = unreadByGroup
        fun fetchUnread(): Map<String, Int> = runCatching {
            val result = api.rpc("chat_unread", JSONObject()) as? JSONArray ?: return@runCatching oldUnread
            javaList(result).mapNotNull { row ->
                val groupId = row.optString("group_id")
                val count = row.optInt("count")
                if (uuid.matches(groupId) && count > 0) groupId to count else null
            }.toMap()
        }.getOrDefault(oldUnread)
        if (id==null) task(quiet,block={api.listGroups() to fetchUnread()},done={ (incoming, unread) ->
            val unchanged=groups.toString()==incoming.toString() && hasHomeSnapshot && unreadByGroup==unread
            unreadByGroup=unread
            hasHomeSnapshot=true;groups=incoming;snapshotOwner=api.currentUserId()
            if(!quiet||!unchanged) render(keepScroll=quiet)
            else if(::banner.isInitialized && banner.text.startsWith("Couldn’t sync")) banner.visibility=View.GONE
        }) else task(quiet,block={
            val detail=api.group(id)
            val history=if(wantActivity) api.rpc("activity",JSONObject().put("group_id",id)) as? JSONArray else null
            Triple(detail,history,fetchUnread())
        },done={ (detail,history,unread) ->
            if(activeGroup!=id)return@task
            val unchanged=group?.toString()==detail.toString()&&(!wantActivity||activityItems?.toString()==history?.toString())&&unreadByGroup==unread
            unreadByGroup=unread
            group=detail
            if(wantActivity)activityItems=history?:JSONArray()
            snapshotOwner=api.currentUserId()
            if(!quiet||!unchanged) render(keepScroll=quiet)
            else if(::banner.isInitialized && banner.text.startsWith("Couldn’t sync")) banner.visibility=View.GONE
        })
    }

    private fun renderGroup() {
        val record=group
        if(record==null){
            eyebrow(body,"SHARED GROUP",25);heading(body,"Opening your group.",30f)
            place(body,action("Retry"){refresh()},14);return
        }
        val currency=record.optString("currency","INR")
        val members=record.optJSONArray("members")?:JSONArray()
        val entries=record.optJSONArray("entries")?:JSONArray()
        val known=javaList(members)
        val totals=LedgerMath.balances(members,entries)
        val user=api.currentUserId().orEmpty()
        val net=totals[user]?:0L
        eyebrow(body,"GROUP LEDGER   /   ${record.optString("kind","Friends").uppercase()}",23)
        heading(body,record.optString("name","Group"),38f)
        place(body,label("${known.size} members   ·   $currency",14f,muted),6)
        val actions=row()
        weighted(actions,action("Add expense",1){showExpense(record)})
        weighted(actions,action("Refresh"){refresh()},8)
        if(user==record.optString("owner"))weighted(actions,action("Invite QR"){showInvite(record)},8)
        place(body,actions,14)
        val unread = unreadByGroup[record.optString("id")] ?: 0
        val chatTitle = if (unread > 0) "Group chat · ${if (unread > 99) "99+" else unread.toString()} unread" else "Group chat"
        place(body,action(chatTitle){openGroupChat(record.optString("id"),record.optString("name","Group"))},8)
        val highlight=card(forest)
        eyebrow(highlight,if(net<0) "YOU OWE" else if(net>0) "YOU ARE OWED" else "YOUR BALANCE",0,lime)
        heading(highlight,LedgerMath.money(abs(net),currency),34f,6,Color.WHITE)
        if(net==0L)place(highlight,label("Settled up",13f,lime),4)
        place(body,highlight,14)
        val nav=row()
        listOf("Expenses","Balances","Members","Activity").forEachIndexed { index,key ->
            weighted(nav,action(key,if(key==groupTab)2 else 0){
                if (!busy && groupTab!=key) { groupTab=key; render(); if(key=="Activity")refresh() }
            }.apply { textSize=12f;setPadding(dp(3),dp(7),dp(3),dp(7)) },if(index==0)0 else 4)
        }
        place(body,nav,15)
        when(groupTab) {
            "Balances" -> {
                for(member in known) {
                    val value=totals[member.optString("id")]?:0L
                    itemRow(member.optString("name","Member"),if(value<0) "Owes others" else if(value>0) "Is owed" else "Settled",LedgerMath.money(abs(value),currency),if(value<0)rust else forest)
                }
            }
            "Members" -> {
                for (member in known) {
                    val id=member.optString("id")
                    itemRow(member.optString("name","Member")+(if(id==user) " (you)" else ""),if(id==record.optString("owner"))"Group owner" else "Group member","",forest)
                }
                val archivedAtHome=javaList(groups).firstOrNull{it.optString("id")==activeGroup}?.optBoolean("archived")?:archived
                place(body,action(if(archivedAtHome)"Unarchive for me" else "Archive for me"){
                    val id=record.optString("id")
                    task(block={api.rpc("set_group_archive",JSONObject().put("group_id",id).put("archived",!archivedAtHome))},done={
                        showHome();notify(if(archivedAtHome)"Group moved to Active." else "Group archived for you.")
                    })
                },14)
            }
            "Activity" -> {
                val activity=activityItems
                if(activity==null)place(body,label("Loading group activity…",14f,muted),14)
                else if(activity.length()==0)place(body,label("No recorded group activity yet.",14f,muted),14)
                else for (event in javaList(activity)) {
                    val action=event.optString("action").replace('_',' ').replaceFirstChar{it.uppercase()}
                    itemRow(action.ifBlank{"Group updated"},listOf(string(event,"actor_name"),string(event,"title")).filter { it.isNotBlank() }.joinToString(" · "), "",forest)
                }
            }
            else -> {
                if(entries.length()==0)place(body,label("No expenses yet. Add the first shared cost.",14f,muted),14)
                val names=known.associate{it.optString("id") to it.optString("name","Member")}
                for(e in javaList(entries)) {
                    val settlement=e.optString("kind")=="settlement"
                    val payer=names[e.optString("payer")]?:"A member"
                    val recipient=names[e.optString("recipient")]?:"another member"
                    val detail=if(settlement)"$payer paid $recipient" else "$payer paid · ${e.optString("category","Other")}"
                    val date=string(e,"entry_date")
                    val note=string(e,"note")
                    itemRow(e.optString("title",if(settlement)"Settlement" else "Expense"),listOf(detail,date,note).filter{it.isNotBlank()}.joinToString("\n"),LedgerMath.money(e.optLong("amount"),currency),forest)
                }
            }
        }
    }
    private fun itemRow(title:String, description:String, trailing:String, trailingColor:Int){
        val shell = row().apply { background=chrome(sheet,14,edge);setPadding(dp(12),dp(13),dp(12),dp(13)) }
        val text=column().apply{setPadding(0,0,dp(8),0)}
        place(text,label(title,15f,ink,true));if(description.isNotBlank())place(text,label(description,12f,muted),5)
        shell.addView(text,LinearLayout.LayoutParams(0,-2,1f))
        if(trailing.isNotBlank())shell.addView(label(trailing,14f,trailingColor,true))
        place(body,shell,8)
    }

    private fun showForm(title:String, caption:String, submitText:String,
                         configure:(LinearLayout)->Unit={},
                         submit:(LinearLayout,TextView,android.widget.Button,AlertDialog)->Unit) {
        if (busy || currentDialog?.isShowing==true || isFinishing) return
        val form=column().apply { setPadding(dp(19),dp(8),dp(19),dp(10));setBackgroundColor(paper) }
        place(form,label(caption,14f,muted),3)
        configure(form)
        val error=label("",14f,rust,true).apply{visibility=View.GONE;accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE}
        place(form,error,8)
        val wrap=ScrollView(this).apply{addView(form)}
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(wrap).setNegativeButton("Cancel",null).setPositiveButton(submitText,null).create()
        dialog.setOnDismissListener {
            if (currentDialog === dialog) {
                currentDialog = null
                reviewingAppLink = null
                handler.post { showPendingAppLink() }
            }
        }
        currentDialog=dialog;dialog.show()
        val button=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.setTextColor(forest)
        button.setOnClickListener{if(!busy){error.visibility=View.GONE;submit(form,error,button,dialog)}}
    }
    private fun formError(error:TextView,message:String){error.text=message;error.visibility=View.VISIBLE}
    private fun showNewGroup(){
        lateinit var title:EditText
        lateinit var kind:Spinner
        lateinit var currency:Spinner
        showForm("New group","Create a private group that immediately appears on Evenly web.","Create",configure={form->
            title=entryField(form,"Group name",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,max=80)
            kind=option(form,"Group type",groupKinds,3)
            currency=option(form,"Currency",currencies)
        }){_,error,submit,dialog->
            val name=title.text.toString().trim()
            if(name.isEmpty()){title.error="Enter a group name.";return@showForm}
            val groupKind=kind.selectedItem.toString(); val cur=currency.selectedItem.toString(); val mine=displayName()
            submit.isEnabled=false;dialog.setCancelable(false)
            task(block={api.createGroup(name,groupKind,cur,mine)},done={id->
                dialog.dismiss();archived=false;openGroup(id)
            },failed={message->submit.isEnabled=true;dialog.setCancelable(true);formError(error,message)})
        }
    }
    private fun parseInvite(raw: String): String? = InviteQr.parse(raw)

    private fun showJoin(initial: String, scanned: Boolean = false) {
        lateinit var code: EditText
        val caption = if (scanned) "Review this Evenly invite. You will only join the group when you confirm."
                      else "Scan a group QR with your camera, or paste the link or code the owner shared with you."
        showForm(if (scanned) "Review group invite" else "Join a group", caption, "Join group", configure = { form ->
            if (!scanned) place(form, action("Scan invite QR", 1) {
                if (!busy) {
                    currentDialog?.dismiss()
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(this, InviteScannerActivity::class.java), InviteQr.scanRequest)
                }
            }, 10)
            code = entryField(form, "Invite code or link", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, initial, 320)
        }) { _, error, submit, dialog ->
            val invite = parseInvite(code.text.toString()) ?: run { code.error = "Enter a valid Evenly invitation."; return@showForm }
            val mine = displayName()
            submit.isEnabled = false; dialog.setCancelable(false)
            task(block = { api.join(invite, mine) }, done = { id ->
                dialog.dismiss(); archived = false; openGroup(id)
            }, failed = { message -> submit.isEnabled = true; dialog.setCancelable(true); formError(error, message) })
        }
    }
    private fun showInvite(record: JSONObject) {
        showForm("Generate invite", "Share a seven-day QR and link. A new invite replaces this group’s previous invite on web and Android.", "Generate") { _, error, submit, dialog ->
            val id = record.optString("id")
            submit.isEnabled = false; dialog.setCancelable(false)
            task(block = {
                val code = InviteQr.parse(api.rpc("invite", JSONObject().put("group_id", id))?.toString().orEmpty())
                    ?: error("Evenly did not return a valid invite.")
                Pair(code, InviteQr.bitmap(code))
            }, done = { (code, picture) ->
                dialog.dismiss()
                inviteCard(record.optString("name", "Group"), code, picture)
            }, failed = { message -> submit.isEnabled = true; dialog.setCancelable(true); formError(error, message) })
        }
    }

    private fun inviteCard(groupName: String, code: String, picture: android.graphics.Bitmap) {
        val link = InviteQr.link(code)
        val contents = column().apply {
            setPadding(dp(18), dp(6), dp(18), dp(10)); setBackgroundColor(paper)
        }
        eyebrow(contents, "SEVEN-DAY GROUP INVITE")
        place(contents, label(groupName, 21f, ink, true), 5)
        place(contents, label("Others can scan this code in Evenly Android or with their phone camera.", 14f, muted), 7)
        val qrFrame = FrameLayout(this).apply { background = chrome(Color.WHITE, 16, edge) }
        val qrImage = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "Scannable Evenly group invitation"
            setImageBitmap(picture)
        }
        val panelWidth = minOf(dp(235), (resources.displayMetrics.widthPixels - dp(100)).coerceAtLeast(dp(124)))
        qrFrame.addView(qrImage, FrameLayout.LayoutParams(panelWidth, panelWidth, Gravity.CENTER).apply {
            topMargin = dp(7); bottomMargin = dp(7)
        })
        qrFrame.minimumHeight = panelWidth + dp(14)
        place(contents, qrFrame, 12)
        val actions = row()
        weighted(actions, action("Copy link") {
            val clip = ClipData.newPlainText("Evenly invite", link)
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            android.widget.Toast.makeText(this, "Invite link copied.", android.widget.Toast.LENGTH_SHORT).show()
        })
        weighted(actions, action("Share link") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Share Evenly invite"))
        }, 8)
        place(contents, actions, 10)
        place(contents, action("Share QR image", 1) {
            runCatching { InviteQr.openShareImage(this, code, picture) }.onFailure {
                android.widget.Toast.makeText(this, "Couldn’t share the QR image. Try sharing the link.", android.widget.Toast.LENGTH_LONG).show()
            }
        }, 8)
        val content = ScrollView(this).apply { addView(contents) }
        val dialog = AlertDialog.Builder(this).setTitle("Invite to group").setView(content).setPositiveButton("Done", null).create()
        dialog.setOnDismissListener { if (currentDialog === dialog) currentDialog = null }
        currentDialog = dialog
        dialog.show()
    }

    private fun showExpense(record:JSONObject) {
        val members=javaList(record.optJSONArray("members")?:JSONArray())
        if(members.isEmpty()) {notify("No members are available. Refresh this group before saving.",true);return}
        val currency=record.optString("currency","INR")
        lateinit var title:EditText;lateinit var amount:EditText;lateinit var note:EditText;lateinit var day:EditText
        lateinit var category:Spinner;lateinit var payer:Spinner
        val people=mutableListOf<CheckBox>()
        val requestId=UUID.randomUUID().toString()
        var lastDraft:List<Any>?=null
        showForm("Add expense","Split a new expense equally among the selected group members.","Save expense",configure={form->
            title=entryField(form,"Expense name",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,max=120)
            amount=entryField(form,"Amount ($currency)",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,max=15)
            category=option(form,"Category",categories)
            payer=option(form,"Paid by",members.map{it.optString("name","Member")},members.indexOfFirst{it.optString("id")==api.currentUserId()}.coerceAtLeast(0))
            place(form,label("Split equally between",13f,ink,true),12)
            for(member in members) {
                val view=CheckBox(this).apply{text=member.optString("name","Member");isChecked=true;minHeight=dp(44);buttonTintList=ColorStateList.valueOf(forest)}
                people.add(view);place(form,view)
            }
            day=entryField(form,"Expense date (YYYY-MM-DD)",InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE,LocalDate.now().toString(),10)
            note=entryField(form,"Note (optional)",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,max=500)
        }){_,error,submit,dialog->
            val typedTitle=title.text.toString().trim()
            val amountMinor=runCatching{LedgerMath.parseMinor(amount.text.toString(),currency)}.getOrNull()
            val dayText=runCatching{LocalDate.parse(day.text.toString().trim()).toString()}.getOrNull()
            if(typedTitle.isBlank()){title.error="Enter an expense name.";return@showForm}
            if(amountMinor==null||amountMinor<=0L){amount.error="Enter a positive, exact amount in $currency without commas.";return@showForm}
            if(dayText==null){day.error="Use the format YYYY-MM-DD.";return@showForm}
            val participants=members.filterIndexed{i,_->people[i].isChecked}.map{it.optString("id")}
            if(participants.isEmpty()){formError(error,"Select at least one member to split with.");return@showForm}
            val split=JSONObject()
            LedgerMath.equalSplit(amountMinor,participants).forEach{(person,share)->split.put(person,share)}
            val id=record.optString("id");val paidBy=members[payer.selectedItemPosition].optString("id")
            val categoryName=category.selectedItem.toString();val noteText=note.text.toString().trim()
            val draft=listOf(id,typedTitle,noteText,categoryName,amountMinor,paidBy,split.toString(),dayText)
            if(lastDraft!=null&&lastDraft!=draft){
                formError(error,"Retry with the same details to avoid adding this expense twice. Cancel and refresh if you need to change it.");return@showForm
            }
            lastDraft=draft
            submit.isEnabled=false;dialog.setCancelable(false)
            task(block={api.saveExpense(id,typedTitle,noteText,categoryName,amountMinor,paidBy,split,dayText,requestId)},done={
                dialog.dismiss();groupTab="Expenses";render();refresh(quiet=true);notify("Saved to the shared Evenly ledger.")
            },failed={message->submit.isEnabled=true;dialog.setCancelable(true);formError(error,message)})
        }
    }
}
