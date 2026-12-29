package dev.notifyalarm

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.text.TextWatcher
import android.text.Editable
import androidx.core.content.FileProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import dev.notifyalarm.core.AlarmEngine
import dev.notifyalarm.core.AlarmNotifications
import dev.notifyalarm.core.AlarmStore
import dev.notifyalarm.core.AlarmSoundSettings
import dev.notifyalarm.core.AlarmVolume
import dev.notifyalarm.core.AlertImportance
import dev.notifyalarm.core.DndCheck
import dev.notifyalarm.sync.AckSync
import dev.notifyalarm.sync.ClientAccount
import dev.notifyalarm.sync.ClientApi
import dev.notifyalarm.sync.ClientPolicy
import dev.notifyalarm.sync.ClientOnboarding
import dev.notifyalarm.sync.ClientRegistration
import dev.notifyalarm.sync.GoogleAuthGateway
import dev.notifyalarm.updates.UpdateClient
import dev.notifyalarm.updates.UpdateLifecycle
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.Executor

/** Local-first test screen. No server API key or Firebase credentials in source. */
class MainActivity : Activity() {
    companion object {
        private val eventTime = java.time.format.DateTimeFormatter
            .ofPattern("dd MMM yyyy • HH:mm:ss", java.util.Locale.forLanguageTag("th-TH"))
            .withChronology(java.time.chrono.ThaiBuddhistChronology.INSTANCE)
            .withZone(java.time.ZoneId.of("Asia/Bangkok"))

        internal fun recordedTime(millis: Long): String =
            eventTime.format(java.time.Instant.ofEpochMilli(millis)) + " น. (UTC+7)"

        internal var authLookup: (String) -> ClientApi.AuthConfig? = { ClientApi.authConfig(it) }
        internal var authExecutor: Executor = Executor { Thread(it, "notify-auth-config").start() }
        internal fun resetAuthDiscovery() {
            authLookup = { ClientApi.authConfig(it) }
            authExecutor = Executor { Thread(it, "notify-auth-config").start() }
        }
    }
    private lateinit var status: TextView
    private lateinit var warning: TextView
    private lateinit var summary: TextView
    private lateinit var acknowledgeButton: Button
    private lateinit var active: TextView
    private lateinit var remote: TextView
    private lateinit var sound: TextView
    private lateinit var volumeSettingsButton: Button
    private lateinit var ackStatus: TextView
    private lateinit var accountStatus: TextView
    private lateinit var accountMessage: TextView
    private lateinit var serverInput: EditText
    private lateinit var userInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var passwordLoginButton: Button
    private lateinit var googleLoginButton: Button
    private lateinit var passwordChangeButton: Button
    private lateinit var passwordRecoveryButton: Button
    private lateinit var accountSettings: LinearLayout
    private var authConfigLoading = false
    private var resumedOnce = false
    private var authConfig: ClientApi.AuthConfig? = null
    private var authConfigBase: String? = null
    private val googleBusy = AtomicBoolean(false)
    private val authEpoch = AtomicLong(0)
    private var googleTicket: ClientAccount.LoginTicket? = null

    private fun invalidateGoogle(): Long = synchronized(ClientAccount.lock) {
        val epoch = authEpoch.incrementAndGet()
        googleTicket?.let { ClientAccount.cancelTicket(this, it) }
        googleTicket = null
        epoch
    }
    private lateinit var deviceInput: EditText
    private lateinit var updateMessage: TextView
    private lateinit var updater: UpdateClient
    private val updateBusy = AtomicBoolean(false)
    private val updateLifecycle = UpdateLifecycle()
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { updateStatus(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlarmVolume.recoverOnOpen(this)
        updater = UpdateClient(applicationContext)
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
        val navy = Color.parseColor("#132D48")
        val teal = Color.parseColor("#006D68")
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            addView(layout)
            setOnApplyWindowInsetsListener { _, insets ->
                @Suppress("DEPRECATION")
                layout.setPadding(insets.systemWindowInsetLeft + dp(16), insets.systemWindowInsetTop + dp(16),
                    insets.systemWindowInsetRight + dp(16), insets.systemWindowInsetBottom + dp(32))
                insets
            }
        })
        var group = layout
        fun text(value: String, size: Float = 15f, parent: LinearLayout = group) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(if (size >= 18) navy else Color.parseColor("#40566B"))
            if (size >= 18) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(4), 0, dp(4))
            parent.addView(this)
        }
        fun button(label: String, parent: LinearLayout = group, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x26006D68), rounded(Color.parseColor("#E6F4F2"), 12), null)
            setTextColor(teal)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { action() }
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        fun card(color: Int = Color.WHITE) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(color, 20)
            setPadding(dp(16), dp(12), dp(16), dp(16))
            layout.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        fun section(title: String) {
            val container = card()
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            lateinit var toggle: Button
            toggle = button("+   " + title, container) {
                val open = body.visibility == View.GONE
                body.visibility = if (open) View.VISIBLE else View.GONE
                toggle.text = (if (open) "−   " else "+   ") + title
            }
            toggle.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            container.addView(body)
            group = body
        }
        text("Notify Alarm", 26f).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.ic_alarm)?.apply { setTint(teal) }, null, null, null)
            compoundDrawablePadding = dp(10)
        }
        group = card(navy)
        text("เหตุการณ์รอรับทราบ").setTextColor(Color.parseColor("#A6EAE1"))
        summary = text("", 26f).apply { setTextColor(Color.WHITE) }
        acknowledgeButton = button("รับทราบทั้งหมด / หยุดเสียง") {
            AlarmEngine.acknowledgeAll(this)
            updateStatus()
        }
        warning = text("").apply { setTextColor(Color.parseColor("#FFDC99")) }
        active = text("").apply { setTextColor(Color.WHITE) }
        val accountPrimary = card()
        group = accountPrimary
        text("บัญชีรับแจ้งเตือน", 20f)
        googleLoginButton = button("Sign in with Google", accountPrimary) { googleLogin() }
        accountStatus = text(ClientRegistration.status(this), parent = accountPrimary)
        accountMessage = text("กำลังเตรียมการเข้าสู่ระบบ…", parent = accountPrimary)
        button("ตรวจการเชื่อมต่ออีกครั้ง", accountPrimary) { refreshAuthConfig() }
        button("ตั้งค่าขั้นสูง", accountPrimary) {
            accountSettings.visibility = if (accountSettings.visibility == View.GONE) View.VISIBLE else View.GONE
        }
        accountSettings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            accountPrimary.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun input(hint: String, secret: Boolean = false) = EditText(this).apply {
            this.hint = hint
            if (secret) inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            accountSettings.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        serverInput = input("HTTPS server URL เช่น https://example.com")
        serverInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                invalidateGoogle()
                googleBusy.set(false)
                authConfig = null
                authConfigBase = null
                authConfigLoading = false
                if (::googleLoginButton.isInitialized) {
                    googleLoginButton.isEnabled = true
                    showAuthMode()
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        userInput = input("ชื่อผู้ใช้ (บัญชีเดียวกันทั้งสองเครื่อง)")
        passwordInput = input("รหัสผ่าน", true)
        deviceInput = input("ชื่อเครื่อง เช่น โทรศัพท์ของฉัน")
        passwordLoginButton = button("เข้าสู่ระบบด้วยรหัสผ่านเดิม", accountSettings) { login() }
        section("จัดการอุปกรณ์และออกจากระบบ")
        button("ตรวจสอบ / ส่งลงทะเบียนอีกครั้ง") {
            requestFirebaseRegistration()
            accountTask { session ->
                val result = ClientApi.call(session.base, "/v1/client/session", session.bearer)
                if (result.status == 401) ClientAccount.requireLogin(this, session.generation)
                if (result.status == 200) ClientRegistration.enqueue(this)
                if (result.status == 200) "ตรวจสอบเซสชันแล้ว กำลังลงทะเบียน" else "ตรวจสอบไม่ได้ กรุณาดูสถานะบัญชี"
            }
        }
        button("ดูคีย์ที่อนุญาตและเครื่องที่ลงทะเบียน") {
            accountTask { session ->
                if (session.mustChange) "ต้องเปลี่ยนรหัสผ่านก่อน" else {
                    val keys = ClientApi.call(session.base, "/v1/client/keys", session.bearer)
                    val devices = ClientApi.call(session.base, "/v1/client/devices", session.bearer)
                    if (keys.status != 200 || devices.status != 200) "อ่านรายการเครื่องไม่ได้ กรุณาตรวจเซสชัน" else {
                        val items = devices.body.optJSONArray("items")
                        val names = (0 until (items?.length() ?: 0)).mapNotNull { i ->
                            items?.optJSONObject(i)?.let { device ->
                                val label = device.optString("device_name").take(80)
                                "$label: ${if (device.optBoolean("active")) "ใช้งาน" else "ไม่ใช้งาน"}"
                            }
                        }
                        "คีย์ที่อนุญาต: ${keys.body.optJSONArray("items")?.length() ?: 0} · เครื่อง: ${names.size}\n" +
                            names.take(20).joinToString("\n")
                    }
                }
            }
        }
        passwordChangeButton = button("เปลี่ยนรหัสผ่าน", accountSettings) { changePassword() }
        passwordRecoveryButton = button("ยืนยันออกจากระบบที่ค้างด้วยรหัสผ่านบัญชีเดิม", accountSettings) { recoverLogout() }
        button("ออกจากระบบ (ไม่หยุดเสียงปลุกที่กำลังเล่น)") {
            invalidateGoogle()
            googleBusy.set(false)
            authConfigLoading = false
            showAuthMode()
            if (ClientAccount.session(this) == null) {
                ClientAccount.cancelLogin(this)
                accountMessage.text = "ยกเลิกการเข้าสู่ระบบที่ยังไม่เสร็จ"
                return@button
            }
            if (ClientAccount.markLogout(this)) ClientRegistration.pendingLogout(this)
            accountStatus.text = ClientRegistration.status(this)
        }
        text("เครื่องอื่นที่ใช้บัญชีเดียวกันลงทะเบียนแยกกัน การออกจากระบบมีผลกับ push ครั้งถัดไป ไม่ลบรายการรับทราบและไม่หยุดเสียงที่กำลังเล่น")
        section("เสียงปลุกและการทดสอบ")
        sound = text("")
        button("เลือกเสียงปลุก") { chooseSound() }
        text("เสียงทดสอบจะวนจนกดรับทราบ โปรดตรวจระดับเสียงก่อนเริ่ม แอปไม่รับประกันการปลุกในทุกสถานะ")
        button("ทดสอบเสียงวนจนกดรับทราบ") {
            if (!notificationsEnabled()) {
                Toast.makeText(this, "กรุณาอนุญาตแจ้งเตือนก่อนเริ่มทดสอบ", Toast.LENGTH_LONG).show()
                requestNotifications()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("เริ่มเสียงปลุกวน?")
                    .setMessage("เสียงจะไม่หยุดเอง กรุณาตรวจระดับเสียง และกดรับทราบเพื่อหยุด")
                    .setNegativeButton("ยกเลิก", null)
                    .setPositiveButton("เริ่มทดสอบ") { _, _ ->
                        val ok = AlarmEngine.trigger(this, "test-${UUID.randomUUID()}",
                            "ทดสอบแจ้งเตือนตู้ดับ", "นี่คือเหตุการณ์ทดสอบ ไม่ใช่ข้อมูลจากตู้จริง")
                        if (!ok) Toast.makeText(this, "เริ่มปลุกไม่ได้ ตรวจสถานะด้านล่าง", Toast.LENGTH_LONG).show()
                        updateStatus()
                    }.show()
            }
        }
        button("ลองเริ่มเสียงเหตุการณ์ค้างอีกครั้ง") {
            val pending = AlarmStore.criticalActive(this).firstOrNull()
            if (pending == null) {
                Toast.makeText(this, "ไม่มีเหตุการณ์เสียงปลุกค้าง", Toast.LENGTH_SHORT).show()
            } else {
                AlarmEngine.trigger(this, pending.id, pending.title, pending.message)
                updateStatus()
            }
        }
        section("สิทธิ์และการตั้งค่าระบบ")
        status = text("กำลังตรวจสิทธิ์…")
        button("อนุญาตการแจ้งเตือน") { requestNotifications() }
        button("ตั้งค่าแบตเตอรี่ / การทำงานเบื้องหลัง") {
            openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        button("ตั้งค่าระดับเสียงปลุก") { openSettings(Intent(Settings.ACTION_SOUND_SETTINGS)) }
        text("วิกฤตและด่วนใช้เสียงปลุก จึงดังแม้เครื่องอยู่โหมดเงียบหรือสั่น แต่ถ้า Do Not Disturb ห้าม Alarms (เช่น Total silence) Android จะปิดเสียงนี้ แอปปิด DND แทนผู้ใช้ไม่ได้ ให้อนุญาตสิทธิ์ DND และเลือกอนุญาต Alarms ใน Settings ของระบบ")
        button("อนุญาตสิทธิ์ Do Not Disturb ให้แอปนี้") {
            openSettings(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        button("เปิด Settings ระบบ — ค้นหา Do Not Disturb / Allow Alarms") {
            openSettings(Intent(Settings.ACTION_SETTINGS))
        }
        volumeSettingsButton = button(volumeButtonLabel(AlarmVolume.enabled(this), AlarmVolume.minimum(this))) {
            configureVolume()
        }
        button("ตั้งค่า channel การปลุก") {
            AlarmNotifications.channel(this)
            openSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, AlarmNotifications.CHANNEL_ID))
        }
        button("ตั้งค่า channel เร่งด่วน") {
            AlarmNotifications.channel(this, AlertImportance.URGENT)
            openSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, AlarmNotifications.URGENT_CHANNEL_ID))
        }
        section("สถานะการส่งคำรับทราบ")

        ackStatus = text("กำลังตรวจคิว Ack…")
        button("ลองส่ง Ack ที่ค้างอีกครั้ง") {
            try { AckSync.enqueue(this) } catch (_: Exception) {
                Toast.makeText(this, "ยังจัดคิวส่งไม่ได้ รายการรับทราบยังอยู่ในเครื่อง", Toast.LENGTH_LONG).show()
            }
            updateStatus()
        }
        text("รับทราบหยุดเสียงทันทีโดยไม่รอเน็ต สำหรับเหตุการณ์ใหม่ที่ server แนบ HTTPS Ack route แอปจะจัดคิวส่งเมื่อระบบอนุญาต และแสดงแยกเมื่อ server ยืนยันแล้ว เหตุการณ์รุ่นเก่า/ทดสอบในเครื่องอาจไม่มีช่องทางส่งกลับ ไม่มี full-screen alarm หรือเริ่มเสียงอัตโนมัติหลัง reboot")
        section("การเชื่อมต่อ Firebase")
        val firebaseConfigured = FirebaseApp.getApps(this).any { it.name == FirebaseApp.DEFAULT_APP_NAME }
        remote = text(if (firebaseConfigured)
            "มี Firebase config ใน APK แล้ว — กดปุ่มด้านล่างเพื่อขอ FCM token ยังไม่ได้ยืนยันการรับ push จริง"
            else "ยังไม่ได้ตั้งค่า Firebase — ทดสอบเสียงในเครื่องได้ แต่ยังไม่พร้อมรับเหตุการณ์จาก server")
        button("ตรวจการตั้งค่า Firebase / คัดลอก token") { inspectFirebase() }
        section("อัปเดตแอป")
        text("รุ่นปัจจุบัน ${packageManager.getPackageInfo(packageName, 0).versionName} (${updater.installedCode()})")
        updateMessage = text("ตรวจรุ่นด้วยตนเองจาก GitHub สาธารณะ ไม่มีการใช้ token บัญชี")
        button("ตรวจรุ่นอัปเดต") { updateTask { client, ticket -> client.check(ticket) } }
        button("ดาวน์โหลดและตรวจสอบ APK") { updateTask { client, ticket -> client.download(ticket) } }
        button("ติดตั้งรุ่นที่ตรวจแล้ว") { startUpdateInstall() }
        text("Android จะขอสิทธิ์ติดตั้งจากแหล่งนี้และให้ยืนยันอีกครั้ง การติดตั้งอาจขัดจังหวะเสียงปลุก; แอปจะไม่เปิดตัวติดตั้งเองเมื่อกลับจาก Settings และไม่ยืนยันความสำเร็จจนเห็นรุ่นใหม่ หลังอนุญาตสิทธิ์ให้กดติดตั้งอีกครั้ง เหตุการณ์สำคัญที่เข้ามาระหว่างยืนยันในระบบอาจยังถูกขัดจังหวะได้")
        val existing = ClientAccount.session(this)
        val remembered = ClientAccount.rememberedSetup(this)
        serverInput.setText(ClientOnboarding.initialBase(existing?.base ?: remembered.first))
        deviceInput.setText(ClientOnboarding.initialName(existing?.name ?: remembered.second, Build.MANUFACTURER, Build.MODEL))
        userInput.setText(existing?.username ?: "")
        showAuthMode()
        refreshAuthConfig()
    }

    override fun onResume() {
        super.onResume()
        if (resumedOnce && !googleBusy.get() && !authConfigLoading) refreshAuthConfig()
        resumedOnce = true
        refreshVolumeButton()
        updateLifecycle.resume()
        if (updater.hasHandedOff()) {
            val previous = updater
            updater = UpdateClient(applicationContext)
            updateMessage.text = "กลับจากตัวติดตั้งแล้ว หากยกเลิกหรือไม่สำเร็จ ให้ตรวจรุ่นและดาวน์โหลดใหม่ก่อนติดตั้งอีกครั้ง"
            Thread { previous.dispose() }.start()
        }
        try { AckSync.enqueue(this) } catch (_: Exception) { }
        try {
            ClientRegistration.periodic(this)
            if (ClientAccount.session(this) != null || ClientAccount.pendingLogout(this)) {
                if (!ClientAccount.pendingLogout(this)) requestFirebaseRegistration()
                ClientRegistration.enqueue(this)
            }
        } catch (_: Exception) { }
        handler.post(refresh)
    }
    override fun onPause() {
        updateLifecycle.pause()
        updater.cancelWork()
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onDestroy() {
        invalidateGoogle()
        updater.cancelWork()
        Thread { updater.dispose() }.start()
        super.onDestroy()
    }

    private fun notificationsEnabled(): Boolean = AlarmEngine.notificationsReady(this)

    private fun volumeButtonLabel(enabled: Boolean, minimum: Int): String =
        "ระดับเสียงขั้นต่ำชั่วคราวขณะปลุกสำคัญ (${if (enabled) "เปิด $minimum%" else "ปิด"})"

    private fun refreshVolumeButton() {
        volumeSettingsButton.text = volumeButtonLabel(AlarmVolume.enabled(this), AlarmVolume.minimum(this))
    }

    private fun configureVolume() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(AlarmVolume.minimum(this@MainActivity).toString())
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("ระดับเสียงปลุกขั้นต่ำชั่วคราว (%)")
            .setMessage("ปรับระดับเสียงปลุกทั้งเครื่องชั่วคราว เฉพาะเมื่อวิกฤตเริ่มเล่นจริง อาจมีผลกับเสียงปลุกของแอปอื่นด้วย ค่าเริ่มต้นเปิด 80%; ตั้ง 1–100% หรือกดปิด ไม่เปลี่ยน DND หรือโหมดเงียบ และกู้ระดับเดิมแบบ best effort หลังหยุดเสียง ถ้าระบบฆ่าแอป/force-stop อาจกู้ไม่ได้")
            .setView(input)
            .setNeutralButton("ปิด") { _, _ ->
                try { AlarmVolume.configure(this, false, AlarmVolume.minimum(this)) }
                catch (_: Exception) { Toast.makeText(this, "บันทึกไม่ได้", Toast.LENGTH_SHORT).show() }
                updateStatus()
            }
            .setNegativeButton("ยกเลิก", null)
            .setPositiveButton("เปิด") { _, _ ->
                val value = input.text.toString().toIntOrNull()
                if (value == null || value !in 1..100) {
                    Toast.makeText(this, "กรุณาใส่ 1–100%", Toast.LENGTH_LONG).show()
                } else {
                    try { AlarmVolume.configure(this, true, value) }
                    catch (_: Exception) { Toast.makeText(this, "บันทึกไม่ได้", Toast.LENGTH_SHORT).show() }
                }
                updateStatus()
            }.show()
    }

    private fun updateTask(action: (UpdateClient, Long) -> String) {
        if (!updateBusy.compareAndSet(false, true)) return
        val epoch = updateLifecycle.ticket()
        val client = updater
        val ticket = client.ticket()
        updateMessage.text = "กำลังดำเนินการ…"
        Thread {
            val result = try { action(client, ticket) } catch (error: Exception) {
                "อัปเดตไม่ได้: ${error.message ?: "ลองใหม่ภายหลัง"}"
            }
            updateBusy.set(false)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && updater === client && updateLifecycle.accepts(epoch))
                    updateMessage.text = result
            }
        }.start()
    }

    private fun startUpdateInstall() {
        if (!updateBusy.compareAndSet(false, true)) return
        val epoch = updateLifecycle.ticket()
        val client = updater
        val ticket = client.ticket()
        updateMessage.text = "กำลังตรวจไฟล์อีกครั้ง…"
        Thread {
            val file = try { client.installable(ticket) } catch (error: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && updater === client && updateLifecycle.accepts(epoch))
                        updateMessage.text = error.message ?: "ตรวจไฟล์ไม่ได้"
                    updateBusy.set(false)
                }
                return@Thread
            }
            runOnUiThread {
                try {
                    if (isFinishing || isDestroyed || updater !== client || !updateLifecycle.accepts(epoch))
                        return@runOnUiThread
                    // No automatic installer handoff after a Settings return; this is a fresh button action only.
                    client.guard()
                    if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                        updateMessage.text = "อนุญาตติดตั้งจากแหล่งนี้ใน Settings แล้วกลับมากดติดตั้งอีกครั้ง"
                        openSettings(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")))
                        return@runOnUiThread
                    }
                    client.guard()
                    val uri = FileProvider.getUriForFile(this, "$packageName.updates", file)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(intent)
                    client.markHandedOff()
                    updateMessage.text = "ส่งต่อให้ Android แล้ว ยังไม่ทราบผลการติดตั้ง"
                } catch (error: Exception) {
                    updateMessage.text = "เปิดตัวติดตั้งไม่ได้: ${error.message ?: "ลองใหม่"}"
                } finally { updateBusy.set(false) }
            }
        }.start()
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        } else {
            openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun updateStatus() {
        refreshVolumeButton()
        val audio = getSystemService(AudioManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        val manager = getSystemService(NotificationManager::class.java)
        status.text = "แจ้งเตือนและ channel: ${if (notificationsEnabled()) "อนุญาต" else "ยังไม่อนุญาต / channel ถูกปิด"}\n" +
            "ระดับเสียงปลุก: ${audio.getStreamVolume(AudioManager.STREAM_ALARM)}/${audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)}\n" +
            "สิทธิ์ Do Not Disturb: ${if (manager.isNotificationPolicyAccessGranted) "อนุญาตแล้ว" else "ยังไม่อนุญาต"}\n" +
            (if (DndCheck.blocksAlarms(this)) "⚠ Do Not Disturb กำลังห้าม Alarms — วิกฤตและด่วนจะไม่มีเสียงจนกว่าจะอนุญาต Alarms\n"
            else "DND filter: ${manager.currentInterruptionFilter} (หากบล็อก Alarms เสียงปลุกอาจไม่ดัง)\n") +
            "ขั้นต่ำชั่วคราว: ${if (AlarmVolume.enabled(this)) "เปิด ${AlarmVolume.minimum(this)}%" else "ปิด"}; ปิดเสียง/เปลี่ยนระดับเองอาจทำให้กู้ระดับเดิมไม่ได้หลัง process kill/force-stop\n" +
            "ยกเว้น battery optimization: ${if (power.isIgnoringBatteryOptimizations(packageName)) "ใช่" else "ยังไม่ยืนยัน / ตรวจใน Settings"}\n" +
            "สถานะ engine: ${AlarmStore.status(this)}"
        val records = AlarmStore.active(this)
        val pending = records.isNotEmpty()
        summary.text = if (pending) records.size.toString() + " เหตุการณ์" else "ไม่มีเหตุการณ์ค้าง"
        if (acknowledgeButton.tag != pending) {
            acknowledgeButton.tag = pending
            acknowledgeButton.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (pending) "#C32F40" else "#DDF4F0"))
            acknowledgeButton.setTextColor(if (pending) Color.WHITE else Color.parseColor("#115954"))
        }
        warning.text = listOfNotNull(
            if (!notificationsEnabled()) "ปิดการแจ้งเตือนอยู่ • ตรวจสิทธิ์และการตั้งค่าระบบ" else null,
            if (DndCheck.blocksAlarms(this)) "โหมดห้ามรบกวนกำลังปิดกั้นเสียงปลุก" else null,
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0) "ระดับเสียงปลุกเป็นศูนย์" else null
        ).joinToString("\n")
        warning.visibility = if (warning.text.isEmpty()) View.GONE else View.VISIBLE
        active.visibility = if (pending) View.VISIBLE else View.GONE
        active.text = records.joinToString("\n\n") {
            val level = when (it.importance) {
                AlertImportance.NORMAL -> "ปกติ"
                AlertImportance.URGENT -> "เร่งด่วน"
                AlertImportance.CRITICAL -> "สำคัญ"
            }
            "• $level: ${it.title}\nบันทึกเมื่อ ${recordedTime(it.createdAt)}"
        }
        sound.text = "เสียงที่ใช้: ${AlarmSoundSettings.label(this)}\nเปลี่ยนแล้วมีผลเมื่อเริ่มเสียงครั้งถัดไป หากเล่นไม่ได้จะใช้เสียงสำรองของแอป"
        ackStatus.text = AckSync.status(this)
        accountStatus.text = ClientRegistration.status(this)
    }

    private fun requestFirebaseRegistration() {
        if (FirebaseApp.getApps(this).none { it.name == FirebaseApp.DEFAULT_APP_NAME }) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
            if (!ClientPolicy.token(token)) return@addOnSuccessListener
            val changed = synchronized(ClientAccount.lock) {
                val prefs = getSharedPreferences(dev.notifyalarm.core.AlertMessagingService.PUSH_PREFERENCES, MODE_PRIVATE)
                val changed = prefs.getString(dev.notifyalarm.core.AlertMessagingService.TOKEN_KEY, null) != token
                prefs
                    .edit().putString(dev.notifyalarm.core.AlertMessagingService.TOKEN_KEY, token)
                    .putBoolean("needs_registration", changed || prefs.getBoolean("needs_registration", true)).commit()
                changed
            }
            ClientRegistration.enqueue(this, tokenChanged = changed)
        }
    }

    private fun showAuthMode() {
        val mode = authConfig?.mode
        userInput.visibility = if (mode == "password") View.VISIBLE else View.GONE
        passwordInput.visibility = if (mode == "password") View.VISIBLE else View.GONE
        passwordLoginButton.visibility = if (mode == "password") View.VISIBLE else View.GONE
        passwordChangeButton.visibility = if (mode == "password") View.VISIBLE else View.GONE
        passwordRecoveryButton.visibility = if (mode == "password") View.VISIBLE else View.GONE
        googleLoginButton.visibility = View.VISIBLE
        googleLoginButton.isEnabled = mode == "google" && !authConfigLoading && !googleBusy.get()
    }

    private fun refreshAuthConfig() {
        if (googleBusy.get() || authConfigLoading) return
        val base = ClientPolicy.baseUrl(serverInput.text.toString()) ?: run {
            accountMessage.text = "กรุณากรอก HTTPS server URL ที่ถูกต้อง"; return
        }
        val epoch = invalidateGoogle()
        authConfig = null
        authConfigBase = null
        authConfigLoading = true
        googleBusy.set(false)
        showAuthMode()
        accountMessage.text = "กำลังตรวจวิธีเข้าสู่ระบบ…"
        authExecutor.execute {
            val result = try { authLookup(base) } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed || authEpoch.get() != epoch) return@runOnUiThread
                authConfigLoading = false
                if (ClientPolicy.baseUrl(serverInput.text.toString()) != base) {
                    accountMessage.text = "URL เปลี่ยนแล้ว กรุณาตรวจใหม่"; return@runOnUiThread
                }
                authConfig = result
                authConfigBase = if (result != null) base else null
                showAuthMode()
                accountMessage.text = when (result?.mode) {
                    "password" -> "บริการยังไม่เปิด Google login — ไม่ต้องกรอกบัญชีหรือชื่อเครื่องใหม่ รอเปิด Google ที่บริการแล้วกดตรวจการเชื่อมต่ออีกครั้ง"
                    "google" -> "พร้อมเข้าสู่ระบบด้วย Google · ชื่อเครื่องเตรียมให้อัตโนมัติ"
                    else -> "ยังเชื่อมต่อบริการไม่ได้ ลองตรวจการเชื่อมต่ออีกครั้ง (ไม่กระทบเสียงปลุก)"
                }
            }
        }
    }

    private fun googleLogin() {
        val base = ClientPolicy.baseUrl(serverInput.text.toString())
        val config = authConfig
        if (base == null || base != authConfigBase || config?.mode != "google" ||
            config.projectId == null) {
            accountMessage.text = "กรุณาตรวจวิธีเข้าสู่ระบบของ URL นี้อีกครั้ง"; return
        }
        val name = deviceInput.text.toString().trim()
        val pending = ClientAccount.pendingLogout(this)
        val old = if (pending) ClientAccount.session(this) else null
        if (!pending && !ClientPolicy.deviceName(name)) {
            accountMessage.text = "กรุณากรอกชื่อเครื่อง (1–80 ตัวอักษร)"; return
        }
        if (pending && (old == null || !ClientAccount.logoutAuthenticationRequired(this) ||
                old.base != base)) {
            accountMessage.text = "ไม่มีรายการออกจากระบบที่ต้องยืนยัน Google สำหรับ URL นี้"; return
        }
        if (!pending && ClientAccount.session(this) != null) {
            accountMessage.text = "กรุณาออกจากระบบเดิมก่อนเข้าสู่ระบบใหม่"; return
        }
        if (!GoogleAuthGateway.configuredProject(this, config.projectId)) {
            accountMessage.text = "Firebase project ในแอปไม่ตรงกับ server หรือยังไม่ได้ตั้งค่า"; return
        }
        if (!googleBusy.compareAndSet(false, true)) return
        val ticket = if (pending) null else ClientAccount.loginTicket(this)
        if (!pending && ticket == null) {
            googleBusy.set(false)
            accountMessage.text = "สถานะบัญชีเปลี่ยนแล้ว กรุณาลองใหม่"; return
        }
        val epoch = synchronized(ClientAccount.lock) {
            googleTicket = ticket
            authEpoch.incrementAndGet()
        }
        googleLoginButton.isEnabled = false
        accountMessage.text = "กำลังยืนยันบัญชี Google…"
        GoogleAuthGateway.start(this, config.projectId,
            { !isFinishing && !isDestroyed && authEpoch.get() == epoch }) { firebaseToken ->
            if (isFinishing || isDestroyed || authEpoch.get() != epoch) return@start
            if (firebaseToken == null) {
                finishGoogle(epoch, "ยกเลิกหรือยืนยัน Google ไม่สำเร็จ ตรวจการตั้งค่าแล้วลองใหม่")
                return@start
            }
            Thread {
                val message = try {
                    var response: ClientApi.Reply? = null
                    var saved = false
                    val accepted = ClientRegistration.googleExchange({
                        authEpoch.get() == epoch && authConfigBase == base &&
                            authConfig?.mode == "google" && authConfig?.projectId == config.projectId &&
                            !isFinishing && !isDestroyed && if (pending) {
                                val current = ClientAccount.session(this)
                                current != null && old != null && ClientAccount.pendingLogout(this) &&
                                    ClientAccount.logoutAuthenticationRequired(this) &&
                                    current.generation == old.generation && current.bearer == old.bearer &&
                                    current.base == old.base && current.installation == old.installation &&
                                    current.username == old.username
                            } else ticket != null && ClientAccount.ticketCurrent(this, ticket)
                    }, {
                        ClientApi.googleLogin(base, firebaseToken, old?.installation ?: ticket!!.installation)
                    }) { reply ->
                        response = reply
                        val login = ClientApi.extractGoogleLogin(reply, old?.username)
                        saved = if (login == null) false else if (pending) {
                            ClientAccount.replacePendingBearer(this, old!!, login.second.first,
                                login.second.second)
                        } else ClientAccount.saveLogin(this, ticket!!, base, login.second.first,
                            name, login.first, false, login.second.second)
                        true
                    }
                    if (!accepted) "สถานะบัญชีเปลี่ยนแล้ว ไม่เก็บผลเข้าสู่ระบบที่หมดอายุ"
                    else if (saved) {
                        if (pending) {
                            ClientRegistration.pendingLogout(this)
                            "กำลังส่งคำขอออกจากระบบอีกครั้ง เครื่องยังอาจได้รับแจ้งเตือน"
                        } else {
                            requestFirebaseRegistration()
                            ClientRegistration.enqueue(this)
                            "เข้าสู่ระบบแล้ว กำลังลงทะเบียนเครื่อง"
                        }
                    } else when (response?.status) {
                        401 -> "ยืนยัน Google ไม่สำเร็จ"
                        403 -> "บัญชี Google นี้ไม่ได้รับอนุญาต"
                        503 -> "Google login บน server ยังไม่พร้อม"
                        else -> "เข้าสู่ระบบไม่ได้ หรือข้อมูลตอบกลับไม่ถูกต้อง"
                    }
                } catch (_: Exception) { "เชื่อมต่อไม่ได้ / เก็บเซสชันอย่างปลอดภัยไม่ได้" }
                runOnUiThread { finishGoogle(epoch, message) }
            }.start()
        }
    }

    private fun finishGoogle(epoch: Long, message: String) {
        if (isFinishing || isDestroyed || authEpoch.get() != epoch) return
        googleBusy.set(false)
        showAuthMode()
        accountMessage.text = message
    }

    private fun login() {
        val base = ClientPolicy.baseUrl(serverInput.text.toString())
        if (base == null || base != authConfigBase || authConfig?.mode != "password") {
            accountMessage.text = "กรุณาตรวจวิธีเข้าสู่ระบบของ URL นี้อีกครั้ง"; return
        }
        val username = userInput.text.toString().trim()
        val password = passwordInput.text.toString()
        val name = deviceInput.text.toString().trim()
        passwordInput.text.clear()
        if (username.isBlank() || password.isBlank() || !ClientPolicy.deviceName(name)) {
            accountMessage.text = "กรุณากรอก HTTPS URL ชื่อผู้ใช้ รหัสผ่าน และชื่อเครื่อง (1–80 ตัวอักษร)"
            return
        }
        if (ClientAccount.pendingLogout(this)) {
            accountMessage.text = "รอ server ยืนยันออกจากระบบก่อนเข้าสู่ระบบใหม่"
            return
        }
        if (ClientAccount.session(this) != null) {
            accountMessage.text = "กรุณาออกจากระบบเดิมก่อนเข้าสู่ระบบใหม่"
            return
        }
        val ticket = ClientAccount.loginTicket(this) ?: run {
            accountMessage.text = "สถานะบัญชีเปลี่ยนแล้ว กรุณาลองใหม่"; return
        }
        accountMessage.text = "กำลังเข้าสู่ระบบ…"
        Thread {
            val message = try {
                ClientRegistration.mutateIfCurrent({ ClientAccount.ticketCurrent(this, ticket) }) {
                    val response = ClientApi.login(base, username, password, ticket.installation)
                    val login = ClientApi.extractLogin(response, username)
                    if (login != null && ClientAccount.saveLogin(this, ticket, base, login.first, name,
                            username, login.third, login.second)) {
                        if (!login.third) { requestFirebaseRegistration(); ClientRegistration.enqueue(this) }
                        if (login.third) "เข้าสู่ระบบแล้ว ต้องเปลี่ยนรหัสผ่านก่อนลงทะเบียน" else
                            "เข้าสู่ระบบแล้ว กำลังลงทะเบียนเครื่อง"
                    } else if (response.status == 401) "ชื่อผู้ใช้หรือรหัสผ่านไม่ถูกต้อง" else {
                        "เข้าสู่ระบบไม่สำเร็จ หรือสถานะบัญชีเปลี่ยนแล้ว"
                    }
                } ?: "สถานะบัญชีเปลี่ยนแล้ว ไม่ส่งคำขอเข้าสู่ระบบซ้ำ"
            } catch (_: Exception) { "เชื่อมต่อไม่ได้ / เก็บเซสชันอย่างปลอดภัยไม่ได้" }
            runOnUiThread { if (!isDestroyed) accountMessage.text = message }
        }.start()
    }

    private fun changePassword() {
        val session = ClientAccount.session(this) ?: run {
            accountMessage.text = "กรุณาเข้าสู่ระบบก่อน"; return
        }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun field(hint: String) = EditText(this).apply {
            this.hint = hint
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            container.addView(this)
        }
        val current = field("รหัสผ่านเดิม")
        val replacement = field("รหัสผ่านใหม่ (อย่างน้อย 15 ตัวอักษร)")
        val confirm = field("ยืนยันรหัสผ่านใหม่")
        AlertDialog.Builder(this).setTitle("เปลี่ยนรหัสผ่าน").setView(container)
            .setNegativeButton("ยกเลิก", null).setPositiveButton("เปลี่ยน") { _, _ ->
                val old = current.text.toString()
                val fresh = replacement.text.toString()
                if (!ClientPolicy.password(fresh) || fresh != confirm.text.toString()) {
                    accountMessage.text = "รหัสผ่านใหม่ต้องยาวอย่างน้อย 15 ตัวอักษร ไม่เกิน 128 ไบต์ และตรงกัน"
                } else Thread {
                    val result = try {
                        ClientRegistration.mutateIfCurrent({ ClientAccount.isCurrent(this, session) }) {
                            val response = ClientApi.changePassword(session, old, fresh)
                            val rotated = ClientApi.extractLogin(response, session.username)
                            if (rotated != null && ClientAccount.rotate(this, session, rotated.first,
                                    rotated.third, rotated.second)) {
                                ClientRegistration.enqueue(this)
                                "เปลี่ยนรหัสผ่านแล้ว กำลังลงทะเบียนเครื่อง"
                            } else "เปลี่ยนรหัสผ่านไม่สำเร็จ หรือเซสชันเปลี่ยนแล้ว"
                        } ?: "เซสชันเปลี่ยนแล้ว ไม่ส่งคำขอเปลี่ยนรหัสผ่านซ้ำ"
                    } catch (_: Exception) { "เชื่อมต่อไม่ได้ กรุณาลองใหม่" }
                    runOnUiThread { if (!isDestroyed) accountMessage.text = result }
                }.start()
            }.show()
    }

    private fun recoverLogout() {
        val old = ClientAccount.session(this)
        if (old == null || !ClientAccount.pendingLogout(this) ||
            !ClientAccount.logoutAuthenticationRequired(this)) {
            accountMessage.text = "ไม่มีรายการออกจากระบบที่ต้องยืนยันรหัสผ่าน"; return
        }
        val password = passwordInput.text.toString()
        passwordInput.text.clear()
        if (password.isBlank()) { accountMessage.text = "ใส่รหัสผ่านบัญชีเดิมก่อน"; return }
        accountMessage.text = "กำลังยืนยันเพื่อออกจากระบบ…"
        Thread {
            val message = try {
                ClientRegistration.mutateIfCurrent({
                    ClientAccount.pendingLogout(this) && ClientAccount.logoutAuthenticationRequired(this) &&
                        ClientAccount.session(this)?.let { current ->
                            current.generation == old.generation && current.bearer == old.bearer &&
                                current.base == old.base && current.installation == old.installation &&
                                current.username == old.username
                        } == true
                }) {
                    val reply = ClientApi.login(old.base, old.username, password, old.installation)
                    val rotated = ClientApi.extractLogin(reply, old.username)
                    if (rotated != null && ClientAccount.replacePendingBearer(this, old, rotated.first,
                            rotated.second)) {
                        ClientRegistration.pendingLogout(this)
                        "กำลังส่งคำขอออกจากระบบอีกครั้ง เครื่องยังอาจได้รับแจ้งเตือน"
                    } else "ยืนยันไม่ได้ กรุณาตรวจรหัสผ่านบัญชีเดิม หรือเพิกถอนเครื่องจาก Dashboard"
                } ?: "รายการออกจากระบบเปลี่ยนแล้ว ไม่ส่งคำขอยืนยันซ้ำ"
            } catch (_: Exception) { "เชื่อมต่อไม่ได้ รายการออกจากระบบยังค้างอยู่" }
            runOnUiThread { if (!isDestroyed) accountMessage.text = message }
        }.start()
    }

    private fun accountTask(action: (ClientAccount.Session) -> String) {
        val session = ClientAccount.session(this) ?: run { accountMessage.text = "กรุณาเข้าสู่ระบบก่อน"; return }
        Thread {
            val result = try { action(session) } catch (_: Exception) { "เชื่อมต่อไม่ได้ กรุณาลองใหม่" }
            runOnUiThread { if (!isDestroyed) accountMessage.text = result }
        }.start()
    }

    private fun chooseSound() {
        AlertDialog.Builder(this).setTitle("เลือกเสียงปลุก")
            .setItems(arrayOf("เลือกจากเสียงปลุกของ Android", "นำเข้าไฟล์เสียง (ไม่เกิน 20 MiB)",
                "ใช้เสียงปลุกเริ่มต้นของ Android", "ใช้เสียงสำรองของแอป")) { _, which ->
                try {
                    when (which) {
                        0 -> startActivityForResult(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, AlarmSoundSettings.resolve(this)), 201)
                        1 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }, 202)
                        2 -> AlarmSoundSettings.useDefault(this)
                        3 -> AlarmSoundSettings.useBuiltin(this)
                    }
                    updateStatus()
                } catch (_: Exception) {
                    Toast.makeText(this, "เปิดตัวเลือกเสียงหรือบันทึกค่าไม่ได้", Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("ปิด", null).show()
    }

    @Deprecated("Legacy Activity callback used by this native PoC")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == 201) {
            @Suppress("DEPRECATION")
            val uri = data.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI) ?: return
            try {
                val label = try { RingtoneManager.getRingtone(this, uri)?.getTitle(this) } catch (_: Exception) { null }
                AlarmSoundSettings.useSystem(this, uri, label ?: "เสียงปลุกที่เลือกจาก Android")
                updateStatus()
            } catch (_: Exception) { Toast.makeText(this, "บันทึกเสียงที่เลือกไม่ได้", Toast.LENGTH_LONG).show() }
        } else if (requestCode == 202) {
            val uri = data.data ?: return
            val app = applicationContext
            Toast.makeText(this, "กำลังคัดลอกไฟล์เสียง…", Toast.LENGTH_SHORT).show()
            Thread {
                val success = try {
                    AlarmSoundSettings.importAudio(app, uri, "ไฟล์เสียงส่วนตัว")
                    true
                } catch (_: Exception) { false }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, if (success) "บันทึกเสียงแล้ว ใช้ในการปลุกครั้งถัดไป" else
                            "นำเข้าไม่ได้: ตรวจว่าเป็นไฟล์เสียงที่เล่นได้ ขนาดไม่เกิน 20 MiB และมีพื้นที่ว่าง", Toast.LENGTH_LONG).show()
                        updateStatus()
                    }
                }
            }.start()
        }
    }

    private fun inspectFirebase() {
        val app = FirebaseApp.getApps(this).firstOrNull() ?: FirebaseApp.initializeApp(this)
        if (app == null) {
            remote.text = "ยังไม่ได้ตั้งค่า Firebase: ไม่มี google_app_id / sender ID ของโครงการคุณ อ่าน docs/android-poc-th.md"
            return
        }
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (isFinishing || isDestroyed) return@addOnCompleteListener
            if (!task.isSuccessful) {
                remote.text = "ขอ FCM token ไม่สำเร็จ ตรวจการตั้งค่า Firebase และอินเทอร์เน็ต"
            } else {
                val token = task.result
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FCM device token", token))
                remote.text = "คัดลอก FCM device token แล้ว เก็บเป็นข้อมูลอ่อนไหว ไม่ใช่หลักฐานว่าทดสอบรับ push ผ่าน"
            }
        }
    }

    private fun openSettings(intent: Intent) {
        try { startActivity(intent) } catch (_: Exception) {
            Toast.makeText(this, "เปิด Settings อัตโนมัติไม่ได้ กรุณาเปิดจากระบบ", Toast.LENGTH_LONG).show()
        }
    }
}
