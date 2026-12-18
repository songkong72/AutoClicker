package com.sejun.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import java.util.Locale
import android.view.animation.DecelerateInterpolator
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.content.ClipData
import android.content.ClipboardManager
import android.text.Editable
import android.text.TextWatcher
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.util.Calendar
import kotlin.coroutines.resume

class AutoClickService : AccessibilityService() {

    companion object {
        /** 곰 사냥: 부대를 누를 때 짧은 진동 */
        const val HUNTER_BUZZ_TROOP_MS = 25L
        /** 곰 사냥: 출정을 누를 때 긴 진동(부대 진동과 구별되게) */
        const val HUNTER_BUZZ_MARCH_MS = 80L
        private const val TAG = "AutoClickService"
        private const val CHANNEL_ID = "AutoClickerNotificationChannel"
        private const val NOTIFICATION_ID = 2002

        const val ACTION_STOP_CLICK = "com.sejun.autoclicker.ACTION_STOP_CLICK"
        const val ACTION_CLOSE_ALL = "com.sejun.autoclicker.ACTION_CLOSE_ALL"
        const val ACTION_OPEN_SETTINGS = "com.sejun.autoclicker.ACTION_OPEN_SETTINGS"

        var instance: AutoClickService? = null
            private set

        @Volatile
        var pendingShowOverlays: Boolean = false

        fun isServiceRunning(): Boolean = instance != null

        /** 접근성 서비스 스위치가 시스템 설정에서 켜져 있는지 확인한다(업데이트 직후 재연결 중이어도 true). */
        fun hasAccessibilityPermission(context: Context): Boolean {
            if (isServiceRunning()) return true
            val pkg = context.packageName
            try {
                val enabledServices = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: ""
                val expectedService = "$pkg/${AutoClickService::class.java.name}"
                val expectedShort = "$pkg/.AutoClickService"
                for (service in enabledServices.split(":")) {
                    if (service.equals(expectedService, ignoreCase = true) ||
                        service.equals(expectedShort, ignoreCase = true) ||
                        (service.contains(pkg) && service.contains("AutoClickService"))
                    ) {
                        return true
                    }
                }
            } catch (_: Exception) { }
            val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
            for (service in manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                if (service.id.contains(pkg)) return true
            }
            return false
        }
    }

    private var clickJob: Job? = null
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())
    var isClicking: Boolean = false
        private set

    // Independent WindowManager Views
    private var windowManager: WindowManager? = null
    private var controlView: View? = null
    private var controlParams: WindowManager.LayoutParams? = null
    private var targetView: View? = null
    private var targetParams: WindowManager.LayoutParams? = null

    private var isTargetVisible: Boolean = true
    private var isControlCollapsed: Boolean = false

    private var settingsDialogView: View? = null
    private var settingsDialogParams: WindowManager.LayoutParams? = null

    private var opacityPanelView: View? = null
    private var opacityPanelParams: WindowManager.LayoutParams? = null

    private var rallyPanelHost: RallyPanelHost? = null
    private var rallyRoomSync: RallyRoomSync? = null
    private var rallyPanelRoleAdmin = false
    /** 내 클릭 직전에 과녁을 미리 터치 통과로 바꿔 둔 상태인지. */
    @Volatile private var rallyClickArmed = false

    /** 저장된 타겟 위치를 지금 1회 탭한다 (상대시간 집결의 예약 시각에 호출됨). */
    fun performRallyClickNow() {
        val saved = PreferencesHelper.getSavedRallyTargetPosition(this) ?: run {
            rallyRoomSync?.clickResult = T.a.clickNoPos
            vibrate(80); showToast(T.a.toastNoPos); return
        }
        val target = targetView
        val loc = IntArray(2)
        target?.getLocationOnScreen(loc)
        // 과녁이 화면에 없으면(오버레이를 숨긴 경우) 창 좌표와 화면 좌표의 차이를 알 수 없으므로 0으로 본다.
        // loc이 [0,0]인 채로 params.x를 빼면 좌표가 화면 왼쪽 위 구석으로 틀어진다.
        val offX = if (target != null) loc[0] - (targetParams?.x ?: 0) else 0
        val offY = if (target != null) loc[1] - (targetParams?.y ?: 0) else 0
        val w = if (target != null && target.width > 0) target.width else dpToPx(38)
        val h = if (target != null && target.height > 0) target.height else dpToPx(38)
        val cx = saved.first + offX + w / 2f
        val cy = saved.second + offY + h / 2f
        val dm = resources.displayMetrics
        val armed = rallyClickArmed
        val where = T.a.tapWhere(cx.toInt(), cy.toInt(), dm.widthPixels, dm.heightPixels, target != null, armed)
        rallyRoomSync?.clickResult = T.a.tapSending(where)
        // 과녁 오버레이가 터치를 가로채지 않도록 먼저 투과시킨 뒤 탭한다 (기존 예약 클릭과 동일한 방식).
        setTargetTouchable(false)
        mainHandler.postDelayed({
            val path = Path().apply { moveTo(cx, cy) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    rallyRoomSync?.clickResult = T.a.tapDone(where)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    rallyRoomSync?.clickResult = T.a.tapCancelled(where)
                }
            }
            val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), callback, null)
            Log.d(TAG, "rally click at ($cx, $cy) dispatched=$ok")
            if (!ok) rallyRoomSync?.clickResult = T.a.tapRefused(where)
            showToast(if (ok) T.a.rallyClickToast(cx.toInt(), cy.toInt()) else T.a.clickSendFailed)
            mainHandler.postDelayed({ rallyClickArmed = false; setTargetTouchable(true) }, 500L)
        }, if (armed) 0L else 40L)
    }

    private var rallyRoomCode = ""

    /** 방을 떠나거나 바꿀 때: 패널을 닫고 폴링과 예약된 클릭을 모두 멈춘다. */
    fun leaveRallyRoom() {
        rallyPanelHost?.hide()
        rallyRoomSync?.stop()
        rallyPanelHost = null
        rallyRoomSync = null
        rallyRoomCode = ""
    }

    /**
     * 패널에서 다른 방으로 옮긴다: 이전 방 연결과 예약된 클릭을 끊고, 새 방으로 패널을 다시 연다.
     * 명단 등록은 새 방 연결이 시작될 때 자동으로 된다(registerSelf).
     */
    fun switchRallyRoom(code: String) {
        val prefs = getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)
        // 패널에서 옮길 때는 방을 만들지 않는다("" 로 표시해 예전 버전 허용 규칙도 끈다)
        prefs.edit().putString("cloud_room_number", code).putString("cloud_room_creatable", "").apply()
        RallyRoomHistory.record(prefs, code)
        leaveRallyRoom()
        showToast(T.a.movedRoom(code))
        toggleRallyPanel()
    }

    /**
     * 인증하지 않은 사용자는 연타만 쓴다: 조작판의 집결(깃발)과 헌터(곰) 아이콘을 숨긴다.
     * 조작판을 만들 때와, 앱 화면에서 인증 상태가 바뀌었을 때 부른다.
     */
    fun refreshMemberIcons() {
        val control = controlView ?: return
        val member = PreferencesHelper.hasAccess(this)
        control.findViewById<ImageButton>(R.id.btnRally)?.visibility = if (member) View.VISIBLE else View.GONE
        // 모드 버튼(헌터·순서 클릭)은 숨은 기능이다: 지휘관 화면이고, 집결 패널 제목을 5번 연달아 눌러 개방한 폰에서만 보인다.
        val modeAllowed = hunterAllowed()
        control.findViewById<ImageButton>(R.id.btnBearMode)?.visibility = if (modeAllowed) View.VISIBLE else View.GONE
        if (!modeAllowed) {
            if (HunterModeManager.isHunterModeEnabled) toggleBearMode()
            sequenceUi.hideAll()
            hiddenObjUi.hideAll()
        }
    }

    /** 숨은 모드(헌터·숨은그림찾기·순서 클릭)를 쓸 수 있는지: 지금 지휘관 화면이고, 이 폰에서 개방해 둔 경우만. 집결장 화면에서는 숨긴다. */
    private fun hunterAllowed(): Boolean =
        PreferencesHelper.hasAccess(this) && PreferencesHelper.isAdminMode(this) &&
            getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE).getBoolean("bear_mode_unlocked", false)

    private val hiddenObjUi by lazy {
        HiddenObjectController(
            service = this,
            toast = { showToast(it) },
            vibrate = { vibrate(it) },
            onModeChanged = { refreshModeIcon() },
        )
    }

    /** 모드 목록과 순서 클릭 화면. 헌터/숨은그림찾기는 목록에서 켜고 끄는 것만 넘겨받는다. */
    private val sequenceUi by lazy {
        SequenceClickController(
            service = this,
            toast = { showToast(it) },
            vibrate = { vibrate(it) },
            setTargetTouchable = { setTargetTouchable(it) },
            hunterAllowed = { hunterAllowed() },
            hunterOn = { HunterModeManager.isHunterModeEnabled },
            setHunter = { on -> if (HunterModeManager.isHunterModeEnabled != on) toggleBearMode() },
            editHunter = {
                if (!HunterModeManager.isHunterModeEnabled) toggleBearMode()
                hideBearSetupUi()
                showBearSetupUi() // 위치 다시 잡기
            },
            hiddenObjOn = { hiddenObjUi.isActive },
            hiddenObjReady = { hiddenObjUi.hasApiKey() },
            setHiddenObj = { on -> if (on) hiddenObjUi.activate() else hiddenObjUi.deactivate() },
            editHiddenObj = { hiddenObjUi.showSettingsPopup() },
            onModeChanged = { refreshModeIcon() },
        )
    }

    /**
     * 막대 아이콘의 켜짐/꺼짐 상태를 색 반전으로 표시한다.
     * - 켜짐(active=true): 밝은 컬러 동그라미 배경 + 흰색 아이콘
     * - 꺼짐(active=false): 어두운 반투명 동그라미 배경 + 기본 아이콘 색
     */
    private fun setButtonInverted(btn: ImageButton?, active: Boolean, activeBg: String, idleColor: String) {
        if (btn == null) return
        if (active) {
            btn.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.parseColor(activeBg))
            }
        } else {
            btn.setBackgroundResource(R.drawable.bg_floating_btn_circle)
        }
        val iconColor = Color.parseColor(if (active) "#FFFFFF" else idleColor)
        btn.imageTintList = ColorStateList.valueOf(iconColor)
        btn.setColorFilter(iconColor)
        btn.invalidate()
    }

    private fun refreshRallyIcon() {
        setButtonInverted(
            controlView?.findViewById(R.id.btnRally),
            active = rallyPanelHost?.isShowing == true,
            activeBg = "#2563EB",
            idleColor = "#CBD5E1"
        )
    }

    private fun refreshTargetIcon() {
        val btn = controlView?.findViewById<ImageButton>(R.id.btnToggleTarget) ?: return
        btn.setImageResource(if (isTargetVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
        setButtonInverted(btn, active = !isTargetVisible, activeBg = "#2563EB", idleColor = "#CBD5E1")
    }

    private fun refreshSettingsIcon() {
        setButtonInverted(
            controlView?.findViewById(R.id.btnSettings),
            active = settingsDialogView != null,
            activeBg = "#2563EB",
            idleColor = "#CBD5E1"
        )
    }

    /** 모드 버튼의 색을 켜진 모드나 목록 열림 상태에 맞춰 색 반전한다. */
    private fun refreshModeIcon() {
        val b = controlView?.findViewById<ImageButton>(R.id.btnBearMode) ?: return
        val activeBg = when {
            HunterModeManager.isHunterModeEnabled -> "#10B981"
            hiddenObjUi.isActive -> "#F59E0B"
            sequenceUi.isActive -> "#0284C7"
            sequenceUi.isMenuShowing -> "#2563EB"
            else -> null
        }
        setButtonInverted(b, active = activeBg != null, activeBg = activeBg ?: "#2563EB", idleColor = "#CBD5E1")
    }

    /** 숨은 곰 사냥 모드를 개방한다. 이미 열려 있으면 안내만 한다. 새 집결 팝업과 옛 대화창 양쪽에서 쓴다. */
    fun unlockBearMode() {
        // 지휘관 화면에서만 열린다. 집결장 화면에서는 제목을 눌러도 아무 일도 없다(숨은 기능이라 안내도 하지 않는다).
        if (!PreferencesHelper.isAdminMode(this)) return
        val prefs = getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("bear_mode_unlocked", false)) {
            prefs.edit().putBoolean("bear_mode_unlocked", true).apply()
            controlView?.findViewById<android.widget.ImageButton>(R.id.btnBearMode)?.visibility = View.VISIBLE
            showToast(T.x.hiddenOpened)
        } else {
            showToast(T.x.hiddenAlready)
        }
    }

    /** 앱 첫 화면(방 관리·지휘관 메뉴·설명서)을 연다. */
    fun openHomeScreen() {
        try {
            startActivity(
                Intent(this, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (e: Exception) {
            Log.w(TAG, "앱 화면을 열지 못했다", e)
        }
    }

    fun toggleRallyPanel() {
        val isAdmin = PreferencesHelper.isAdminMode(this)
        if (!PreferencesHelper.hasAccess(this)) {
            Toast.makeText(this, T.a.needAuth, Toast.LENGTH_SHORT).show()
            return
        }
        val wm = windowManager ?: return
        val room = getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)
            .getString("cloud_room_number", "") ?: ""
        if (room.isEmpty()) {
            // 깃발이 아무 반응 없는 것처럼 보이지 않게: 안내와 함께 앱 첫 화면을 열어 바로 방에 입장하게 한다.
            showToast(T.a.openAppJoin)
            openHomeScreen()
            return
        }
        // 방은 소속(서버·연맹) 아래에 있다. 소속을 아직 정하지 않았으면 앱 화면에서 먼저 정하게 한다.
        val group = RallyGroup.load(getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE))
        if (group == null) {
            showToast(T.a.openAppGroup)
            openHomeScreen()
            return
        }
        if (rallyPanelHost != null && (rallyPanelRoleAdmin != isAdmin || rallyRoomCode != room)) { // 권한이나 방이 바뀌면 새로 만든다
            leaveRallyRoom()
        }
        rallyPanelRoleAdmin = isAdmin
        rallyRoomCode = room
        val host = rallyPanelHost ?: run {
            val source = RallyRoomSync(
                dbUrl = firebaseDbUrl, room = room, group = group, isAdmin = isAdmin,
                auth = FirebaseAuthClient(BuildConfig.FIREBASE_API_KEY,
                    load = { getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE).getString("fb_refresh", null) },
                    save = { t -> getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE).edit().putString("fb_refresh", t).apply() }),
                memberId = PreferencesHelper.getRallyMemberId(this),
                getCharacterName = { PreferencesHelper.getRallyCharacterName(this) },
                saveCharacterName = { name -> PreferencesHelper.setRallyCharacterName(this, name) },
                correctionMs = { PreferencesHelper.getClickOffsetMs(this).toLong() },
                setCorrectionMs = { ms -> PreferencesHelper.setClickOffsetMs(this, ms) },
                positionText = {
                    PreferencesHelper.getSavedRallyTargetPosition(this)?.let { T.a.savedPos(it.first, it.second) }
                        ?: T.a.noPosHelp
                },
                positionSaved = { PreferencesHelper.getSavedRallyTargetPosition(this) != null },
                savePosition = {
                    PreferencesHelper.setSavedRallyTargetPosition(this, targetParams?.x ?: 0, targetParams?.y ?: 0)
                    showToast(T.a.posSavedToast)
                },
                onClickDue = { performRallyClickNow() },
                onClickArm = { on -> rallyClickArmed = on; setTargetTouchable(!on) },
                onRallyStart = { rallyPanelHost?.let { if (!it.isShowing) it.show() } },
                onCancel = { },
                onOtherAdminChange = { who -> showToast(T.a.otherAdminChanged(who)) },
                onWriteFailed = { why -> showToast(why) },
                canCreateRoom = {
                    // 앱 첫 화면에서 만든·입장한 방만 새로 만든다. 값이 아예 없으면(예전 버전에서 정한 방) 그대로 허용한다.
                    val p = getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)
                    val f = p.getString("cloud_room_creatable", null)
                    f == null || f == room
                }
            ).also { it.start(); rallyRoomSync = it }
            RallyPanelHost(
                this, wm, source,
                onSecretUnlock = { unlockBearMode() },
                onSwitchRoom = { code -> switchRallyRoom(code) },
                onVisibilityChanged = { refreshRallyIcon() }
            ).also { rallyPanelHost = it }
        }
        host.toggle()
    }

    private var currentIntervalMs: Long = 500L
    private var lastToggleTime: Long = 0L
    private var currentOverlayAlpha: Float = 1.0f
    
    
    private val firebaseDbUrl = RallyRoomSync.DB_URL

    var onStatusChanged: ((Boolean) -> Unit)? = null
    var onClickExecuted: (() -> Unit)? = null
    var onOverlaysVisibilityChanged: ((Boolean) -> Unit)? = null

    // Broadcast receiver for notification action buttons & screen off
    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_STOP_CLICK -> {
                    stopAutoClick()
                    showToast(T.a.stoppedFromNoti)
                }
                ACTION_CLOSE_ALL -> {
                    hideOverlays()
                    showToast(T.a.fullyOff)
                }
                ACTION_OPEN_SETTINGS -> {
                    openSettingsFromOutside()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    stopAutoClick()
                }
            }
        }
    }


    /** 폰이나 이 앱의 언어가 바뀌면 글자 표도 바꾼다. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        T.use(this)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        T.use(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        currentOverlayAlpha = PreferencesHelper.getOverlayAlpha(this)
        Log.d(TAG, "AutoClickService connected.")
        HunterModeManager.loadSettings(this)

        serviceInfo = (serviceInfo ?: AccessibilityServiceInfo()).apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }

        val filter = IntentFilter().apply {
            addAction(ACTION_STOP_CLICK)
            addAction(ACTION_CLOSE_ALL)
            addAction(ACTION_OPEN_SETTINGS)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(actionReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(actionReceiver, filter)
        }

        if (pendingShowOverlays) {
            pendingShowOverlays = false
            mainHandler.post { showOverlays() }
        } else {
            showToast(T.a.serviceReady)
        }
    }

    /**
     * 연타 중에 물리 볼륨 버튼(볼륨 업 또는 다운)을 누르면 즉시 긴급 정지!
     * 연타 중이 아닐 때는 볼륨 키를 건드리지 않는다(곰 사냥 발사는 🐻 발사 버튼으로만 한다).
     */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event?.action == KeyEvent.ACTION_DOWN) {
            val code = event.keyCode
            if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP) {
                if (isClicking) {
                    stopAutoClick()
                    vibrate(60)
                    showToast(T.a.stoppedByVolume)
                    return true
                }
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        // Not needed
    }

    override fun onInterrupt() {
        Log.w(TAG, "AutoClickService interrupted.")
    }

    override fun onDestroy() {
        super.onDestroy()
        MainThreadWatchdog.stop()
        rallyPanelHost?.hide()
        rallyRoomSync?.stop()
        stopAutoClick()
        hideOverlays()
        serviceScope.cancel()
        try {
            unregisterReceiver(actionReceiver)
        } catch (e: Exception) {
            // ignore
        }
        if (instance == this) {
            instance = null
        }
        Log.d(TAG, "AutoClickService destroyed.")
    }

    /** 집결 방·인증·지휘관 관리 등 공용 흐름(전체 앱 화면과 같은 동작을 팝업 탭에서도 실행). */
    private val hub by lazy {
        RallyHub(this) {
            refreshSettingsRallyTab()
            refreshMemberIcons()
        }
    }

    /**
     * 화면에 컨트롤 패널과 조준점 과녁을 띄웁니다.
     * 이미 떠 있다면 기존 상태를 안전하게 리셋하고 새로 띄웁니다!
     */
    fun showOverlays(intervalMs: Long? = null) {
        // 연타는 인증 없이도 쓸 수 있다. 집결·헌터만 회원 전용이고, 그 아이콘은 조작판을 만들 때 숨긴다.
        currentIntervalMs = intervalMs ?: PreferencesHelper.getIntervalMs(this)
        currentOverlayAlpha = PreferencesHelper.getOverlayAlpha(this)
        val wm = windowManager ?: getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        // 기존 뷰가 있다면 리셋
        hideOverlays()

        try {
            createTargetView(wm)
            createControlView(wm)
            showClock()
        } catch (e: Exception) {
            // 메뉴 생성이 실패하면 먼저 붙은 조준점만 남지 않게 모두 걷어 낸다.
            Log.e(TAG, "Overlay creation failed", e)
            hideOverlays()
            showToast(T.a.widgetFailed)
            return
        }
        updateNotification()
        onOverlaysVisibilityChanged?.invoke(true)
        hub.verifyServerAdmin()

        MainThreadWatchdog.start()
    }

    /**
     * 오토클리커 플로팅 위젯들을 화면에서 완전히 닫고 제거합니다.
     */
    fun hideOverlays() {
        // 오버레이를 끌 때 헌터 감시도 같이 끈다(안 끄면 보이지 않는 채로 계속 캡처하고 클릭할 수 있다)
        HunterModeManager.stop()
        hideHunterFireButton()
        hideBearSetupUi()
        sequenceUi.hideAll()
        hiddenObjUi.hideAll()
        hideClock()
        stopAutoClick()
        hideSettingsDialog()
        rallyPanelHost?.hide() // 새 집결 팝업도 함께 닫는다(방 연결은 유지)
        hideOpacityPanel()
        val wm = windowManager ?: return

        // isAttachedToWindow 로 걸러 내지 않는다: addView 직후 첫 프레임 전에는 false라서, 그때 끄면
        // 제거를 건너뛴 채 참조만 지워져 조준점이 화면에 영원히 남는다. 붙지 않은 뷰는 예외로 걸러진다.
        controlView?.let {
            try { wm.removeView(it) } catch (e: Exception) { Log.w(TAG, "Error removing control", e) }
        }
        targetView?.let {
            try { wm.removeView(it) } catch (e: Exception) { Log.w(TAG, "Error removing target", e) }
        }
        controlView = null
        targetView = null
        cancelNotification()
        onOverlaysVisibilityChanged?.invoke(false)
    }

    fun isOverlaysShowing(): Boolean = controlView != null

    /**
     * 과녁 조준점을 화면 중앙으로 소환(리셋)합니다.
     */
    fun recenterTarget() {
        val target = targetView ?: return
        val wm = windowManager ?: return
        val tParams = targetParams ?: return
        val metrics = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(metrics)

        tParams.x = (metrics.widthPixels / 2) - (target.width / 2)
        tParams.y = (metrics.heightPixels / 2) - (target.height / 2)
        PreferencesHelper.setTargetPosition(this, tParams.x, tParams.y)
        isTargetVisible = true
        target.visibility = View.VISIBLE
        try {
            wm.updateViewLayout(target, tParams)
            refreshTargetIcon()
            showToast(T.a.targetCentered)
        } catch (e: Exception) {
            Log.e(TAG, "Error recentering target", e)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    @Suppress("DEPRECATION")
    private fun createTargetView(wm: WindowManager) {
        val target = TargetCrosshairView(this)
        this.targetView = target
        val targetSize = target.targetSizePx

        val metrics = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(metrics)

        // 이전에 저장된 게임 출발 버튼 위치 복원 (없으면 화면 중앙 기본값)
        val savedPos = PreferencesHelper.getTargetPosition(this)
        val defaultStartX = savedPos?.first ?: ((metrics.widthPixels / 2) - (targetSize / 2))
        val defaultStartY = savedPos?.second ?: ((metrics.heightPixels / 2) - (targetSize / 2))

        val params = WindowManager.LayoutParams(
            targetSize,
            targetSize,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultStartX
            y = defaultStartY
        }
        this.targetParams = params

        target.visibility = if (isTargetVisible) View.VISIBLE else View.GONE
        target.alpha = currentOverlayAlpha

        // 과녁 조준점 드래그 리스너 (위치 이동 시 자동으로 게임 버튼 위치 영구 저장!)
        target.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchDownX = 0f
            private var touchDownY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                if (isClicking) return false
                val p = targetParams ?: return false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = p.x
                        startY = p.y
                        touchDownX = event.rawX
                        touchDownY = event.rawY
                        target.setDraggingState(true)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchDownX).toInt()
                        val dy = (event.rawY - touchDownY).toInt()
                        p.x = startX + dx
                        p.y = startY + dy
                        try {
                            wm.updateViewLayout(target, p)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error updating target layout", e)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        target.setDraggingState(false)
                        val pCurrent = targetParams
                        if (pCurrent != null) {
                            PreferencesHelper.setTargetPosition(this@AutoClickService, pCurrent.x, pCurrent.y)
                        }
                        return true
                    }
                }
                return false
            }
        })

        wm.addView(target, params)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun createControlView(wm: WindowManager) {
        val metrics = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(metrics)

        // 초기 위치: 화면 좌측 상단 부근 (가려짐 방지)
        val defaultStartX = dpToPx(16)
        val defaultStartY = (metrics.heightPixels * 0.25f).toInt()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultStartX
            y = defaultStartY
        }
        this.controlParams = params

        val inflater = LayoutInflater.from(this)
        val control = inflater.inflate(R.layout.layout_floating_control, null)
        this.controlView = control
        this.isControlCollapsed = false

        val btnPlayPause = control.findViewById<ImageButton>(R.id.btnPlayPause)
        val btnToggleTarget = control.findViewById<ImageButton>(R.id.btnToggleTarget)
        val btnRally = control.findViewById<ImageButton>(R.id.btnRally)
        val btnBearMode = control.findViewById<ImageButton>(R.id.btnBearMode)
        refreshMemberIcons()
        // 모드 버튼: 누르면 목록(헌터 / 저장한 순서 / 끄기)이 뜬다. 길게 누르면 켜진 모드의 자리를 다시 잡는다.
        btnBearMode?.setOnClickListener {
            vibrate(20)
            hideOpacityPanel()
            sequenceUi.toggleMenu()
        }
        btnBearMode?.setOnLongClickListener {
            vibrate(30)
            hideOpacityPanel()
            when {
                sequenceUi.isActive -> sequenceUi.editActive()
                hiddenObjUi.isActive -> hiddenObjUi.showSettingsPopup()
                HunterModeManager.isHunterModeEnabled -> { hideBearSetupUi(); showBearSetupUi() }
                else -> sequenceUi.showMenu()
            }
            true
        }
        refreshModeIcon()
        val btnSettings = control.findViewById<ImageButton>(R.id.btnSettings)
        val btnClock = control.findViewById<ImageButton>(R.id.btnClock)
        val btnClose = control.findViewById<ImageButton>(R.id.btnClose)
        val btnFoldToggle = control.findViewById<ImageButton>(R.id.btnFoldToggle)
        val collapsibleContainer = control.findViewById<View>(R.id.collapsibleContainer)

        // 1. 재생 / 정지 버튼 (▶ / ⏸)
        updateControlState(isClicking)
        btnPlayPause.setOnClickListener {
            vibrate(30)
            hideOpacityPanel()
            toggleAutoClick()
        }

        // 2. 타겟 조준점 숨기기 / 보이기 토글 버튼 (👁)
        refreshTargetIcon()
        btnToggleTarget.setOnClickListener {
            vibrate(20)
            hideOpacityPanel()
            toggleTargetVisibility()
        }
        btnToggleTarget.setOnLongClickListener {
            vibrate(30)
            hideOpacityPanel()
            recenterTarget()
            true // 이벤트 소비
        }

        // 3. 집결 동시 착탄 및 그룹 작전 팝업 (🚩)
        refreshRallyIcon()
        btnRally?.setOnClickListener {
            vibrate(20)
            hideOpacityPanel()
            toggleRallyPanel()
        }

        // 4. 인게임 실시간 설정 팝업 버튼 (⚙️)
        refreshSettingsIcon()
        btnSettings?.setOnClickListener {
            vibrate(20)
            hideOpacityPanel()
            showSettingsDialog()
        }

        // 5. 초 단위 시계 켜기/끄기 (투명도는 ⚙ 설정 창에서 바꾼다)
        refreshClockIcon()
        btnClock?.setOnClickListener {
            vibrate(20)
            toggleClock()
        }

        // 5. 플로팅 컨트롤러 및 타겟 완전 종료 (✕)
        btnClose.setOnClickListener {
            vibrate(20)
            hideOverlays()
            // 방에 들어가 있으면 화면만 닫히고 방 연결은 남는다: 완전히 꺼진 것으로 오해하지 않게 알린다.
            showToast(if (rallyRoomSync != null) T.a.closedKeepRally else T.a.turnedOff)
        }

        // 6. 접기 / 펼치기 토글 버튼 (^ / v)
        btnFoldToggle.setOnClickListener {
            vibrate(20)
            hideOpacityPanel()
            toggleFold()
        }

        control.alpha = currentOverlayAlpha

        // 플로팅 바 드래그 및 스마트폰 좌/우 옆라인 자석 스냅(Magnetic Snap to Edge) 리스너
        val dragTouchListener = object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchDownRawX = 0f
            private var touchDownRawY = 0f
            private var isDragging = false
            private var snapAnimator: ValueAnimator? = null

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val p = controlParams ?: return false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        snapAnimator?.cancel()
                        startX = p.x
                        startY = p.y
                        touchDownRawX = event.rawX
                        touchDownRawY = event.rawY
                        isDragging = false
                        return false // 일반 버튼 클릭 허용
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchDownRawX).toInt()
                        val dy = (event.rawY - touchDownRawY).toInt()
                        if (!isDragging && (Math.abs(dx) > dpToPx(6) || Math.abs(dy) > dpToPx(6))) {
                            isDragging = true
                            v.isPressed = false
                            hideOpacityPanel() // 드래그 시작 시 열려있던 투명도 패널 닫기
                        }
                        if (isDragging) {
                            val metrics = DisplayMetrics()
                            wm.defaultDisplay.getRealMetrics(metrics)
                            val screenWidth = metrics.widthPixels
                            val screenHeight = metrics.heightPixels
                            val controlWidth = control.width.takeIf { it > 0 } ?: dpToPx(46)
                            val controlHeight = control.height.takeIf { it > 0 } ?: dpToPx(180)
                            p.x = (startX + dx).coerceIn(0, screenWidth - controlWidth)
                            p.y = (startY + dy).coerceIn(dpToPx(40), screenHeight - controlHeight - dpToPx(20))
                            try {
                                wm.updateViewLayout(control, p)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error updating control layout", e)
                            }
                            return true
                        }
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isDragging) {
                            isDragging = false
                            // 휴대폰 좌/우 옆라인으로 자석처럼 찰칵 붙는 애니메이션 (Magnetic Snap to Edge)
                            val metrics = DisplayMetrics()
                            wm.defaultDisplay.getRealMetrics(metrics)
                            val screenWidth = metrics.widthPixels
                            val controlWidth = control.width.takeIf { it > 0 } ?: dpToPx(46)
                            val centerX = p.x + (controlWidth / 2)
                            val targetSnapX = if (centerX < screenWidth / 2) {
                                dpToPx(4) // 왼쪽 옆라인 밀착
                            } else {
                                screenWidth - controlWidth - dpToPx(4) // 오른쪽 옆라인 밀착
                            }

                            snapAnimator = ValueAnimator.ofInt(p.x, targetSnapX).apply {
                                duration = 220L
                                interpolator = DecelerateInterpolator()
                                addUpdateListener { anim ->
                                    p.x = anim.animatedValue as Int
                                    try {
                                        wm.updateViewLayout(control, p)
                                    } catch (e: Exception) {
                                        Log.e(TAG, "Error animating snap", e)
                                    }
                                }
                                addListener(object : AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: Animator) {
                                        vibrate(15) // 자석 착 달라붙는 햅틱 피드백!
                                    }
                                })
                            }
                            snapAnimator?.start()
                            return true
                        }
                    }
                }
                return false
            }
        }

        control.setOnTouchListener(dragTouchListener)
        btnPlayPause.setOnTouchListener(dragTouchListener)
        btnToggleTarget.setOnTouchListener(dragTouchListener)
        btnRally?.setOnTouchListener(dragTouchListener)
        btnSettings?.setOnTouchListener(dragTouchListener)
        btnClock?.setOnTouchListener(dragTouchListener)
        btnClose.setOnTouchListener(dragTouchListener)
        btnFoldToggle.setOnTouchListener(dragTouchListener)

        wm.addView(control, params)
    }

    /**
     * 타겟 조준점 숨기기 / 보이기 토글
     */
    fun toggleTargetVisibility() {
        val target = targetView ?: return

        isTargetVisible = !isTargetVisible
        target.visibility = if (isTargetVisible) View.VISIBLE else View.GONE
        refreshTargetIcon()
        showToast(if (isTargetVisible) T.a.targetShown else T.a.targetHidden)
    }

    /**
     * 타겟 조준점을 지정된 (x, y) 화면 좌표로 즉시 이동
     */
    fun moveTargetViewTo(x: Int, y: Int) {
        mainHandler.post {
            val target = targetView
            val p = targetParams
            if (target != null && p != null) {
                p.x = x
                p.y = y
                try {
                    windowManager?.updateViewLayout(target, p)
                } catch (e: Exception) {
                    Log.e(TAG, "Error moving target view", e)
                }
                if (!isTargetVisible) {
                    isTargetVisible = true
                    target.visibility = View.VISIBLE
                    refreshTargetIcon()
                }
                (target as? TargetCrosshairView)?.pulse()
            }
        }
    }

    /**
     * 사이드 바 접기 / 펼치기 토글 (^ / v)
     * 접으면 시작/정지 버튼만 화면 가장자리에 작게 남음!
     */
    fun toggleFold() {
        val control = controlView ?: return
        val wm = windowManager ?: return
        val params = controlParams ?: return
        val container = control.findViewById<View>(R.id.collapsibleContainer) ?: return
        val btnFold = control.findViewById<ImageButton>(R.id.btnFoldToggle) ?: return

        isControlCollapsed = !isControlCollapsed
        if (isControlCollapsed) {
            container.visibility = View.GONE
            btnFold.setImageResource(R.drawable.ic_chevron_down)
            setButtonInverted(btnFold, active = true, activeBg = "#2563EB", idleColor = "#CBD5E1")
        } else {
            container.visibility = View.VISIBLE
            btnFold.setImageResource(R.drawable.ic_chevron_up)
            setButtonInverted(btnFold, active = false, activeBg = "#2563EB", idleColor = "#CBD5E1")
        }

        try {
            wm.updateViewLayout(control, params)
        } catch (e: Exception) {
            Log.e(TAG, "Error updating folded control layout", e)
        }
    }

    fun hideOpacityPanel() {
        opacityPanelView?.let {
            if (it.isAttachedToWindow) {
                try {
                    windowManager?.removeView(it)
                } catch (e: Exception) {
                    Log.e(TAG, "Error removing opacity panel", e)
                }
            }
        }
        opacityPanelView = null
        opacityPanelParams = null
    }

    /** 바깥 터치로 투명도 패널이 닫힌 시각. 같은 터치의 버튼 클릭이 패널을 다시 여는 것을 막는다. */
    private var opacityPanelClosedByOutsideAt = 0L

    fun toggleOpacityPanel() {
        if (opacityPanelView != null) {
            hideOpacityPanel()
        } else if (System.currentTimeMillis() - opacityPanelClosedByOutsideAt < 600) {
            // 방금 바깥 터치(🌓 버튼 자신 포함)로 닫힌 것 → 그대로 닫힌 채로 둔다.
            opacityPanelClosedByOutsideAt = 0L
        } else {
            showOpacityPanel()
        }
    }

    @SuppressLint("InflateParams")
    /** 컨트롤 바, 과녁, 집결 패널에 같은 투명도를 적용한다. */
    private fun applyOverlayAlpha(a: Float) {
        controlView?.alpha = a
        targetView?.alpha = a
        rallyPanelHost?.applyAlpha(a)
        // 입력/설정 창은 너무 흐려서 조작 못 하는 일이 없도록 최소 40%까지만 흐려진다.
        val dialogA = a.coerceAtLeast(0.4f)
        settingsDialogView?.alpha = dialogA
        opacityPanelView?.alpha = dialogA
    }

    private fun dialogAlpha() = currentOverlayAlpha.coerceAtLeast(0.4f)

    fun showOpacityPanel() {
        if (opacityPanelView != null) {
            hideOpacityPanel()
            return
        }
        val wm = windowManager ?: return
        val control = controlView ?: return
        val cp = controlParams ?: return
        currentOverlayAlpha = PreferencesHelper.getOverlayAlpha(this)

        val themedContext = android.view.ContextThemeWrapper(this, R.style.Theme_AutoClicker)
        val inflater = LayoutInflater.from(themedContext)
        val view = inflater.inflate(R.layout.layout_floating_opacity_panel, null)
        this.opacityPanelView = view
        view.alpha = dialogAlpha()

        val metrics = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(metrics)
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels

        val panelWidth = dpToPx(52)
        val margin = dpToPx(6)
        val controlWidth = control.width.takeIf { it > 0 } ?: dpToPx(46)

        // 플로팅 바가 우측에 있으면 패널은 플로팅 바의 왼쪽에, 좌측에 있으면 오른쪽에 배치!
        val posX = if (cp.x + (controlWidth / 2) > screenWidth / 2) {
            (cp.x - panelWidth - margin).coerceAtLeast(dpToPx(4))
        } else {
            (cp.x + controlWidth + margin).coerceAtMost(screenWidth - panelWidth - dpToPx(4))
        }
        val posY = cp.y.coerceIn(dpToPx(40), screenHeight - dpToPx(240))

        val params = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX
            y = posY
        }
        this.opacityPanelParams = params

        // 윈도우 생성 직후 발생할 수 있는 가짜 ACTION_OUTSIDE 방지
        val panelCreationTime = System.currentTimeMillis()
        
        // 다른 곳(외부) 클릭 시 투명도 레이어창 닫기!
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                if (System.currentTimeMillis() - panelCreationTime > 200) {
                    // 🌓 버튼을 다시 눌러 닫는 경우: 바깥 터치(DOWN)로 먼저 닫히고 곧이어 버튼 클릭이
                    // 들어오므로, 그 클릭이 패널을 다시 열지 않게 시각을 기록해 둔다.
                    opacityPanelClosedByOutsideAt = System.currentTimeMillis()
                    hideOpacityPanel()
                }
                true
            } else {
                false
            }
        }

        val btn100 = view.findViewById<TextView>(R.id.btnLevel100)
        val btn80 = view.findViewById<TextView>(R.id.btnLevel80)
        val btn60 = view.findViewById<TextView>(R.id.btnLevel60)
        val btn40 = view.findViewById<TextView>(R.id.btnLevel40)
        val btn20 = view.findViewById<TextView>(R.id.btnLevel20)

        val levels = listOf(
            Pair(btn100, 1.0f),
            Pair(btn80, 0.8f),
            Pair(btn60, 0.6f),
            Pair(btn40, 0.4f),
            Pair(btn20, 0.2f)
        )

        fun updateLevelHighlight(selectedAlpha: Float) {
            levels.forEach { (btn, a) ->
                if (Math.abs(a - selectedAlpha) < 0.11f) {
                    btn.setBackgroundResource(R.drawable.bg_chip_selected)
                    btn.setTextColor(Color.WHITE)
                } else {
                    btn.setBackgroundResource(R.drawable.bg_chip_normal)
                    btn.setTextColor(Color.parseColor("#E2E8F0"))
                }
            }
        }

        updateLevelHighlight(currentOverlayAlpha)

        levels.forEach { (btn, a) ->
            btn.setOnClickListener {
                vibrate(20)
                currentOverlayAlpha = a
                applyOverlayAlpha(a)
                PreferencesHelper.setOverlayAlpha(this, a)
                updateLevelHighlight(a)
                showToast(T.a.opacityToast((a * 100).toInt()))
            }
        }

        wm.addView(view, params)
    }

    /** 막대가 이미 떠 있을 때 앱 아이콘이나 알림을 누르면 큰 화면 대신 2탭 설정 팝업만 연다. */
    fun openSettingsFromOutside() {
        if (!isOverlaysShowing()) showOverlays()
        if (settingsDialogView == null) showSettingsDialog()
    }

    fun hideSettingsDialog() {
        settingsDialogView?.let {
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(it.windowToken, 0)
            } catch (_: Exception) { }
            if (it.isAttachedToWindow) {
                try { windowManager?.removeView(it) } catch (e: Exception) { Log.e(TAG, "Error removing settings dialog", e) }
            }
        }
        settingsDialogView = null
        settingsDialogParams = null
        refreshSettingsIcon()
    }

    @SuppressLint("InflateParams")
    fun showSettingsDialog() {
        if (settingsDialogView != null) {
            hideSettingsDialog()
            return
        }
        val wm = windowManager ?: return
        val themedContext = android.view.ContextThemeWrapper(this, R.style.Theme_AutoClicker)
        val inflater = LayoutInflater.from(themedContext)
        val view = inflater.inflate(R.layout.layout_dialog_floating_settings, null)
        this.settingsDialogView = view
        view.alpha = dialogAlpha()

        // 명시적으로 320dp 폭 지정하여 찌그러짐 완벽 방지!
        val params = WindowManager.LayoutParams(
            dpToPx(320),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
        this.settingsDialogParams = params

        // 창을 끌어서 옮긴다. 가운데 기준 위치라 화면 밖으로 나가지 않게 양쪽 한도를 둔다.
        val dragLayout = view as? RallyDragLayout
        dragLayout?.let { drag ->
            var sx = 0; var sy = 0
            drag.onDragStart = { sx = params.x; sy = params.y }
            drag.onDragMove = { dx, dy ->
                val dm = resources.displayMetrics
                val (x, y) = OverlayDragBounds.centered(sx + dx.toInt(), sy + dy.toInt(), dm.widthPixels, dm.heightPixels, view.width, view.height)
                params.x = x; params.y = y
                try { wm.updateViewLayout(view, params) } catch (_: Exception) { }
            }
        }

        val btnClose = view.findViewById<ImageButton>(R.id.btnDialogClose)
        val btnTabClick = view.findViewById<TextView>(R.id.btnTabClick)
        val btnTabRally = view.findViewById<TextView>(R.id.btnTabRally)
        val btnTabGift = view.findViewById<TextView>(R.id.btnTabGift)
        val panelTabClick = view.findViewById<View>(R.id.panelTabClick)
        val panelTabRally = view.findViewById<View>(R.id.panelTabRally)
        val panelTabGift = view.findViewById<LinearLayout>(R.id.panelTabGift)
        val btnSave = view.findViewById<Button>(R.id.btnDialogSave)
        val etInterval = view.findViewById<EditText>(R.id.dialogEtInterval)

        val giftTabBinder = GiftCodeTabBinder(
            context = this,
            container = panelTabGift,
            defaultServerProvider = { hub.group()?.server.orEmpty() },
            vibrate = { vibrate(it) },
            toast = { showToast(it) },
            onOpenWeb = {
                applyOverlayAlpha(currentOverlayAlpha)
                hideSettingsDialog()
                mainHandler.post {
                    try {
                        GiftCodeActivity.open(this)
                    } catch (t: Throwable) {
                        Log.e(TAG, "기프트 코드 창 열기 실패", t)
                        showToast(T.a.giftWebFallback(t.javaClass.simpleName))
                    }
                }
            },
        ).also { it.bind() }

        fun switchPopupTab(tabIndex: Int) {
            giftTabBinder.hideKeyboard()
            panelTabClick.visibility = if (tabIndex == 0) View.VISIBLE else View.GONE
            panelTabRally.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE
            panelTabGift.visibility = if (tabIndex == 2) View.VISIBLE else View.GONE
            val tabs = listOf(btnTabClick, btnTabRally, btnTabGift)
            tabs.forEachIndexed { idx, btn ->
                val on = idx == tabIndex
                btn.setBackgroundResource(if (on) R.drawable.bg_chip_selected else 0)
                btn.setTextColor(Color.parseColor(if (on) "#FFFFFF" else "#94A3B8"))
            }
            dragLayout?.scrollArea = if (tabIndex == 2) giftTabBinder.listScrollView else null
            dragLayout?.visibleListHeight = if (tabIndex == 2) ({ dpToPx(148) }) else null
            if (tabIndex == 1) {
                hub.verifyServerAdmin()
                refreshSettingsRallyTab()
            } else if (tabIndex == 2) {
                giftTabBinder.onTabShown()
            }
        }
        btnTabClick.setOnClickListener { vibrate(15); switchPopupTab(0) }
        btnTabRally.setOnClickListener { vibrate(15); switchPopupTab(1) }
        btnTabGift.setOnClickListener { vibrate(15); switchPopupTab(2) }
        bindSettingsRallyTab(view)

        val chip100 = view.findViewById<TextView>(R.id.dialogChip100)
        val chip200 = view.findViewById<TextView>(R.id.dialogChip200)
        val chip500 = view.findViewById<TextView>(R.id.dialogChip500)
        val chip1000 = view.findViewById<TextView>(R.id.dialogChip1000)

        val tabInfinite = view.findViewById<TextView>(R.id.dialogTabInfinite)
        val tabCount = view.findViewById<TextView>(R.id.dialogTabCount)
        val tabTimer = view.findViewById<TextView>(R.id.dialogTabTimer)

        val tvInfiniteDesc = view.findViewById<TextView>(R.id.dialogTvInfiniteDesc)
        val layoutCount = view.findViewById<View>(R.id.dialogLayoutCountInput)
        val layoutTimer = view.findViewById<View>(R.id.dialogLayoutTimerInput)

        val etCount = view.findViewById<EditText>(R.id.dialogEtCount)
        val etMin = view.findViewById<EditText>(R.id.dialogEtTimerMin)
        val etSec = view.findViewById<EditText>(R.id.dialogEtTimerSec)

        val chipCount50 = view.findViewById<TextView>(R.id.dialogChipCount50)
        val chipCount100 = view.findViewById<TextView>(R.id.dialogChipCount100)
        val chipCount300 = view.findViewById<TextView>(R.id.dialogChipCount300)

        val chipTimer1m = view.findViewById<TextView>(R.id.dialogChipTimer1m)
        val chipTimer3m = view.findViewById<TextView>(R.id.dialogChipTimer3m)

        val tvAlphaPercent = view.findViewById<TextView>(R.id.dialogTvAlphaPercent)
        val chipAlpha100 = view.findViewById<TextView>(R.id.dialogChipAlpha100)
        val chipAlpha80 = view.findViewById<TextView>(R.id.dialogChipAlpha80)
        val chipAlpha60 = view.findViewById<TextView>(R.id.dialogChipAlpha60)
        val chipAlpha40 = view.findViewById<TextView>(R.id.dialogChipAlpha40)

        var selectedMode = PreferencesHelper.getRepeatMode(this)
        var selectedAlpha = currentOverlayAlpha

        fun updateTabs(mode: RepeatMode) {
            selectedMode = mode
            val selBg = R.drawable.bg_chip_selected
            val norBg = R.drawable.bg_chip_normal
            val white = Color.WHITE
            val crispLight = Color.parseColor("#E2E8F0")

            tabInfinite.setBackgroundResource(if (mode == RepeatMode.INFINITE) selBg else norBg)
            tabInfinite.setTextColor(if (mode == RepeatMode.INFINITE) white else crispLight)

            tabCount.setBackgroundResource(if (mode == RepeatMode.COUNT) selBg else norBg)
            tabCount.setTextColor(if (mode == RepeatMode.COUNT) white else crispLight)

            tabTimer.setBackgroundResource(if (mode == RepeatMode.TIMER) selBg else norBg)
            tabTimer.setTextColor(if (mode == RepeatMode.TIMER) white else crispLight)

            tvInfiniteDesc.visibility = if (mode == RepeatMode.INFINITE) View.VISIBLE else View.GONE
            layoutCount.visibility = if (mode == RepeatMode.COUNT) View.VISIBLE else View.GONE
            layoutTimer.visibility = if (mode == RepeatMode.TIMER) View.VISIBLE else View.GONE
        }

        fun updateSpeedChips(selectedMs: Long) {
            val chips = listOf(
                Pair(chip100, 100L),
                Pair(chip200, 200L),
                Pair(chip500, 500L),
                Pair(chip1000, 1000L)
            )
            chips.forEach { (chip, ms) ->
                if (ms == selectedMs) {
                    chip.setBackgroundResource(R.drawable.bg_chip_selected)
                    chip.setTextColor(Color.WHITE)
                } else {
                    chip.setBackgroundResource(R.drawable.bg_chip_normal)
                    chip.setTextColor(Color.parseColor("#E2E8F0"))
                }
            }
        }

        fun updateAlphaChips(alpha: Float) {
            selectedAlpha = alpha
            tvAlphaPercent.text = "${(alpha * 100).toInt()}%"
            val chips = listOf(
                Pair(chipAlpha100, 1.0f),
                Pair(chipAlpha80, 0.8f),
                Pair(chipAlpha60, 0.6f),
                Pair(chipAlpha40, 0.4f)
            )
            chips.forEach { (chip, a) ->
                if (Math.abs(a - alpha) < 0.11f) {
                    chip.setBackgroundResource(R.drawable.bg_chip_selected)
                    chip.setTextColor(Color.WHITE)
                } else {
                    chip.setBackgroundResource(R.drawable.bg_chip_normal)
                    chip.setTextColor(Color.parseColor("#E2E8F0"))
                }
            }
        }

        // 현재 설정값 로드
        val curInterval = PreferencesHelper.getIntervalMs(this)
        etInterval.setText(ClickSummary.seconds(curInterval))
        updateSpeedChips(curInterval)

        updateTabs(selectedMode)
        updateAlphaChips(selectedAlpha)

        etCount.setText(PreferencesHelper.getRepeatCount(this).toString())
        val dur = PreferencesHelper.getRepeatDurationSec(this)
        etMin.setText((dur / 60).toString())
        etSec.setText((dur % 60).toString())

        // 탭 클릭 리스너
        tabInfinite.setOnClickListener { updateTabs(RepeatMode.INFINITE) }
        tabCount.setOnClickListener { updateTabs(RepeatMode.COUNT) }
        tabTimer.setOnClickListener { updateTabs(RepeatMode.TIMER) }

        // 속도 프리셋 칩 클릭
        chip100.setOnClickListener { etInterval.setText(ClickSummary.seconds(100L)); updateSpeedChips(100L) }
        chip200.setOnClickListener { etInterval.setText(ClickSummary.seconds(200L)); updateSpeedChips(200L) }
        chip500.setOnClickListener { etInterval.setText(ClickSummary.seconds(500L)); updateSpeedChips(500L) }
        chip1000.setOnClickListener { etInterval.setText(ClickSummary.seconds(1000L)); updateSpeedChips(1000L) }

        // 횟수 칩 클릭
        chipCount50.setOnClickListener { etCount.setText("50") }
        chipCount100.setOnClickListener { etCount.setText("100") }
        chipCount300.setOnClickListener { etCount.setText("300") }

        // 시간 칩 클릭
        chipTimer1m.setOnClickListener { etMin.setText("1"); etSec.setText("0") }
        chipTimer3m.setOnClickListener { etMin.setText("3"); etSec.setText("0") }

        // 투명도 프리셋 칩 클릭
        chipAlpha100.setOnClickListener {
            updateAlphaChips(1.0f)
            applyOverlayAlpha(1.0f)
        }
        chipAlpha80.setOnClickListener {
            updateAlphaChips(0.8f)
            applyOverlayAlpha(0.8f)
        }
        chipAlpha60.setOnClickListener {
            updateAlphaChips(0.6f)
            applyOverlayAlpha(0.6f)
        }
        chipAlpha40.setOnClickListener {
            updateAlphaChips(0.4f)
            applyOverlayAlpha(0.4f)
        }

        btnClose.setOnClickListener {
            vibrate(15)
            // 취소 시 기존 투명도 복원
            applyOverlayAlpha(currentOverlayAlpha)
            hideSettingsDialog()
        }

        btnSave.setOnClickListener {
            vibrate(25)
            val newInterval = ClickSummary.parseSeconds(etInterval.text.toString()) ?: 500L
            PreferencesHelper.setIntervalMs(this, newInterval)
            currentIntervalMs = newInterval

            PreferencesHelper.setRepeatMode(this, selectedMode)

            val newCount = etCount.text.toString().toIntOrNull() ?: 100
            PreferencesHelper.setRepeatCount(this, newCount)

            val m = etMin.text.toString().toIntOrNull() ?: 1
            val s = etSec.text.toString().toIntOrNull() ?: 0
            PreferencesHelper.setRepeatDurationSec(this, (m * 60) + s)

            currentOverlayAlpha = selectedAlpha
            PreferencesHelper.setOverlayAlpha(this, selectedAlpha)
            applyOverlayAlpha(selectedAlpha)

            showToast(T.a.settingsApplied(ClickSummary.seconds(newInterval), when (selectedMode) {
                RepeatMode.INFINITE -> T.a.modeInfinite
                RepeatMode.COUNT -> T.a.countTimes(newCount)
                RepeatMode.TIMER -> T.a.minSec(m, s)
            }, (selectedAlpha * 100).toInt()))
            hideSettingsDialog()
            onStatusChanged?.invoke(isClicking) // 앱 첫 화면의 설정 요약 한 줄을 새 값으로
        }

        wm.addView(view, params)
        refreshSettingsIcon()
    }

    /** 설정 팝업의 "집결 · 관리" 탭 버튼 동작을 연결하고 현재 상태에 맞게 채운다. */
    private fun bindSettingsRallyTab(view: View) {
        view.findViewById<View>(R.id.dialogSegUser)?.setOnClickListener {
            if (!PreferencesHelper.isUserView(this)) hub.enterUserView()
        }
        view.findViewById<View>(R.id.dialogSegLeader)?.setOnClickListener {
            if (PreferencesHelper.isUserView(this)) hub.setUserView(false)
            if (PreferencesHelper.isAdminMode(this)) hub.switchToLeader()
        }
        view.findViewById<View>(R.id.dialogSegAdmin)?.setOnClickListener {
            if (PreferencesHelper.isUserView(this)) hub.setUserView(false)
            if (!PreferencesHelper.isAdminMode(this)) hub.enterFromRoster(askCodeIfNot = true)
        }

        view.findViewById<View>(R.id.btnDialogAuthAction)?.setOnClickListener {
            when {
                PreferencesHelper.isUserView(this) ->
                    if (hub.roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null) != null) hub.openRepRequest() else hub.showVerificationDialog()
                PreferencesHelper.isAdminMode(this) -> hub.showAdminMenu()
                PreferencesHelper.isRosterAdmin(this) -> hub.enterFromRoster(askCodeIfNot = true)
                hub.roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null) != null -> hub.openRepRequest()
                else -> hub.showVerificationDialog()
            }
        }

        view.findViewById<View>(R.id.tvDialogRoomGroup)?.setOnClickListener { hub.showGroupSheet() }
        view.findViewById<View>(R.id.btnDialogPickRoom)?.setOnClickListener { hub.showRoomChooser() }
        view.findViewById<View>(R.id.btnDialogShareRoom)?.setOnClickListener { hub.shareCurrentRoom() }
        view.findViewById<View>(R.id.btnDialogChangeRoom)?.setOnClickListener { hub.showRoomChooser() }
        view.findViewById<View>(R.id.btnDialogManage)?.setOnClickListener { hub.showAdminMenu() }
        view.findViewById<View>(R.id.btnDialogManual)?.setOnClickListener {
            applyOverlayAlpha(currentOverlayAlpha)
            hideSettingsDialog()
            ManualActivity.open(this)
        }
        view.findViewById<View>(R.id.btnDialogOpenRally)?.setOnClickListener {
            if (!PreferencesHelper.hasAccess(this)) {
                showToast(T.a.needAuthToast)
                hub.showVerificationDialog()
                return@setOnClickListener
            }
            if (hub.group() == null) {
                hub.showGroupSheet()
                return@setOnClickListener
            }
            if ((hub.roomPrefs().getString("cloud_room_number", "") ?: "").isEmpty()) {
                showToast(T.a.joinRoomFirst)
                hub.showRoomChooser()
                return@setOnClickListener
            }
            applyOverlayAlpha(currentOverlayAlpha)
            hideSettingsDialog()
            toggleRallyPanel()
        }
        refreshSettingsRallyTab()
    }

    /** 설정 팝업이 열려 있을 때 "집결 · 관리" 탭의 역할·인증·방 카드 표시를 최신 상태로 맞춘다. */
    private fun refreshSettingsRallyTab() {
        val view = settingsDialogView ?: return
        val prefs = hub.roomPrefs()
        val userView = PreferencesHelper.isUserView(this)
        val adminMode = PreferencesHelper.isAdminMode(this)
        val roster = PreferencesHelper.isRosterAdmin(this) && !userView
        val seg = RoleSwitch.model(prefs.getBoolean("is_owner_cached", false), PreferencesHelper.isRosterAdmin(this), userView, adminMode)

        view.findViewById<View>(R.id.dialogRoleSegments)?.visibility = if (seg.visible) View.VISIBLE else View.GONE
        val segUser = view.findViewById<TextView>(R.id.dialogSegUser)
        val segLeader = view.findViewById<TextView>(R.id.dialogSegLeader)
        val segAdmin = view.findViewById<TextView>(R.id.dialogSegAdmin)
        segUser?.visibility = if (seg.showUser) View.VISIBLE else View.GONE
        listOf(segUser to RoleSwitch.Seg.USER, segLeader to RoleSwitch.Seg.LEADER, segAdmin to RoleSwitch.Seg.ADMIN).forEach { (tv, s) ->
            if (tv == null) return@forEach
            val on = s == seg.selected
            tv.setBackgroundResource(if (on) R.drawable.bg_chip_selected else 0)
            tv.setTextColor(Color.parseColor(if (on) "#FFFFFF" else "#94A3B8"))
        }

        val cardAuth = view.findViewById<View>(R.id.dialogCardAuth)
        val tvAuthTitle = view.findViewById<TextView>(R.id.tvDialogAuthTitle)
        val tvAuthSub = view.findViewById<TextView>(R.id.tvDialogAuthSub)
        val btnAuth = view.findViewById<TextView>(R.id.btnDialogAuthAction)
        val showAuthCard = !(!userView && (adminMode || roster))
        cardAuth?.visibility = if (showAuthCard) View.VISIBLE else View.GONE
        if (showAuthCard) {
            val req = prefs.getString(AdminRosterUi.KEY_REQUEST, null)
            when {
                userView -> {
                    tvAuthTitle?.text = T.a.previewTitle
                    tvAuthTitle?.setTextColor(Color.parseColor("#FBBF24"))
                    if (req != null) {
                        tvAuthSub?.text = T.a.repPendingPrefix + RallyRoles.groupLabel(req) + T.a.previewPendingTail
                        btnAuth?.text = T.a.checkApproved
                    } else {
                        tvAuthSub?.text = T.a.previewBody
                        btnAuth?.text = T.a.verify
                    }
                }
                req != null -> {
                    tvAuthTitle?.text = T.a.repPendingTitle
                    tvAuthTitle?.setTextColor(Color.parseColor("#FBBF24"))
                    tvAuthSub?.text = RallyRoles.groupLabel(req) + T.a.repPendingTail
                    btnAuth?.text = T.a.checkApproved
                }
                PreferencesHelper.isVerified(this) -> {
                    val uid = PreferencesHelper.getVerifiedUserId(this)
                    tvAuthTitle?.text = T.a.verifiedTitle
                    tvAuthTitle?.setTextColor(Color.parseColor("#34D399"))
                    tvAuthSub?.text = if (uid.isNotEmpty()) T.a.verifiedId(uid) else T.a.verifiedBody
                    btnAuth?.text = T.a.changeAuth
                }
                else -> {
                    tvAuthTitle?.text = T.a.lockedTitle
                    tvAuthTitle?.setTextColor(Color.parseColor("#FBBF24"))
                    tvAuthSub?.text = T.a.lockedBody
                    btnAuth?.text = T.a.verify
                }
            }
        }

        val hasAccess = PreferencesHelper.hasAccess(this)
        view.findViewById<View>(R.id.dialogCardRoom)?.visibility = if (hasAccess) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.btnDialogOpenRally)?.visibility = if (hasAccess) View.VISIBLE else View.GONE
        if (hasAccess) {
            val room = prefs.getString("cloud_room_number", "") ?: ""
            val hasRoom = room.isNotEmpty()
            view.findViewById<TextView>(R.id.tvDialogRoomGroup)?.text =
                (hub.group()?.label ?: T.a.setGroup) + if (hub.groupLocked() || hub.leaderLocked()) " 🔒" else " ›"
            view.findViewById<TextView>(R.id.tvDialogRoleChip)?.text = if (adminMode) T.s.commander else T.s.leader
            view.findViewById<View>(R.id.rowDialogRoomNumber)?.visibility = if (hasRoom) View.VISIBLE else View.GONE
            view.findViewById<TextView>(R.id.tvDialogRoomNumber)?.text = room
            view.findViewById<TextView>(R.id.tvDialogRoomSummary)?.text =
                RoomChooser.summaryFromLine(RoomListCache.load(prefs).firstOrNull { it.first == room }?.second).orEmpty()
            val status = listOf(
                when {
                    hasRoom -> ""
                    adminMode -> T.a.pickOrCreate
                    else -> T.a.pickRoom
                },
                hub.rosterStatus
            ).filter { it.isNotEmpty() }.joinToString("\n")
            val tvStatus = view.findViewById<TextView>(R.id.tvDialogRoomStatus)
            tvStatus?.text = status
            tvStatus?.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE

            view.findViewById<View>(R.id.btnDialogPickRoom)?.visibility = if (hasRoom) View.GONE else View.VISIBLE
            view.findViewById<View>(R.id.rowDialogRoomActions)?.visibility = if (hasRoom || adminMode) View.VISIBLE else View.GONE
            view.findViewById<View>(R.id.btnDialogShareRoom)?.visibility = if (adminMode && hasRoom) View.VISIBLE else View.GONE
            view.findViewById<View>(R.id.btnDialogChangeRoom)?.visibility = if (hasRoom) View.VISIBLE else View.GONE
            view.findViewById<View>(R.id.btnDialogManage)?.visibility = if (adminMode) View.VISIBLE else View.GONE
        }
    }

    fun toggleAutoClick() {
        // 정지는 지연/쿨다운 없이 0.001초 만에 즉각 실행!
        if (isClicking) {
            stopAutoClick()
            vibrate(30)
            showToast(T.a.stoppedTap)
            return
        }

        // 시작할 때만 더블 클릭 방지
        val now = SystemClock.elapsedRealtime()
        if (now - lastToggleTime < 250L) {
            return
        }
        lastToggleTime = now

        val target = targetView
        if (target == null) {
            showToast(T.a.targetNotReady)
            return
        }

        // 절대 물리 화면 좌표(상태 표시줄 포함)를 정확히 가져옴
        val location = IntArray(2)
        target.getLocationOnScreen(location)
        
        val centerX = location[0] + target.width / 2f
        val centerY = location[1] + target.height / 2f

        currentIntervalMs = PreferencesHelper.getIntervalMs(this)
        startAutoClick(centerX, centerY, currentIntervalMs)
        vibrate(50)
    }

    private fun setTargetTouchable(touchable: Boolean) {
        val target = targetView ?: return
        val params = targetParams ?: return
        val wm = windowManager ?: return

        val oldFlags = params.flags
        params.flags = if (touchable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }

        if (oldFlags != params.flags && target.isAttachedToWindow) {
            try {
                wm.updateViewLayout(target, params)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update target touchable state", e)
            }
        }
    }

    private fun updateControlState(isClickingState: Boolean) {
        val control = controlView ?: return
        val btnPlay = control.findViewById<ImageButton>(R.id.btnPlayPause) ?: return

        if (isClickingState) {
            btnPlay.setImageResource(R.drawable.ic_pause)
            setButtonInverted(btnPlay, active = true, activeBg = "#10B981", idleColor = "#CBD5E1")
        } else {
            btnPlay.setImageResource(R.drawable.ic_play)
            setButtonInverted(btnPlay, active = false, activeBg = "#10B981", idleColor = "#CBD5E1")
        }
        updateNotification()
    }

    fun startAutoClick(x: Float, y: Float, intervalMs: Long) {
        if (isClicking) {
            stopAutoClick()
        }

        isClicking = true
        mainHandler.post {
            setTargetTouchable(false) // 연타 중에는 과녁이 터치를 가로채지 않도록 통과 설정!
            updateControlState(true)
            onStatusChanged?.invoke(true)
        }

        val repeatMode = PreferencesHelper.getRepeatMode(this)
        val targetCount = PreferencesHelper.getRepeatCount(this)
        val targetDurationSec = PreferencesHelper.getRepeatDurationSec(this)

        val modeDesc = when (repeatMode) {
            RepeatMode.INFINITE -> T.a.repInfinite
            RepeatMode.COUNT -> T.a.repeatN(targetCount)
            RepeatMode.TIMER -> T.a.timerDesc(targetDurationSec / 60, targetDurationSec % 60)
        }
        showToast(T.a.tapStarted(modeDesc))
        Log.d(TAG, "Starting robust infinite auto click at ($x, $y) with $intervalMs ms and $modeDesc")

        clickJob = serviceScope.launch {
            val pulseRunnable = Runnable {
                (targetView as? TargetCrosshairView)?.pulse()
                onClickExecuted?.invoke()
            }

            var clickCount = 0
            val startRealtime = SystemClock.elapsedRealtime()

            // 한 번만 클릭되고 멈추는 현상을 100% 방지하는 신뢰성 높은 주기적 무한 연타 엔진
            while (isActive && isClicking) {
                try {
                    val clickPath = Path().apply {
                        moveTo(x, y)
                    }
                    val stroke = GestureDescription.StrokeDescription(clickPath, 0L, 35L)
                    val gesture = GestureDescription.Builder().addStroke(stroke).build()

                    // 콜백 대기로 인한 정지/지연을 원천 차단하는 비동기 디스패치
                    dispatchGesture(gesture, null, null)

                    mainHandler.post(pulseRunnable)
                } catch (e: Exception) {
                    Log.e(TAG, "Error dispatching gesture", e)
                }

                if (!isActive || !isClicking) break

                clickCount++

                // 1) 횟수 지정 모드 체크
                if (repeatMode == RepeatMode.COUNT && clickCount >= targetCount) {
                    mainHandler.post {
                        stopAutoClick()
                        showToast(T.a.countDone(targetCount))
                    }
                    break
                }

                // 2) 타이머 지정 모드 체크
                if (repeatMode == RepeatMode.TIMER) {
                    val elapsedSec = (SystemClock.elapsedRealtime() - startRealtime) / 1000L
                    if (elapsedSec >= targetDurationSec) {
                        mainHandler.post {
                            stopAutoClick()
                            val m = targetDurationSec / 60
                            val s = targetDurationSec % 60
                            showToast(T.a.timerDone(m, s))
                        }
                        break
                    }
                }

                delay(intervalMs.coerceAtLeast(50L))
            }
        }
    }

    fun stopAutoClick() {
        isClicking = false
        clickJob?.cancel()
        clickJob = null
        mainHandler.post {
            setTargetTouchable(true) // 정지되면 다시 과녁을 손으로 드래그할 수 있도록 복구!
            updateControlState(false)
            onStatusChanged?.invoke(false)
        }
        Log.d(TAG, "Stopped auto click.")
    }

    private fun updateNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                T.a.notiChannel,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = T.a.notiChannelDesc
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getBroadcast(
            this, 0,
            Intent(ACTION_OPEN_SETTINGS),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val stopIntent = PendingIntent.getBroadcast(
            this, 1,
            Intent(ACTION_STOP_CLICK),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val closeIntent = PendingIntent.getBroadcast(
            this, 2,
            Intent(ACTION_CLOSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val title = when {
            isClicking -> T.a.notiRunning
            else -> T.a.notiIdle
        }
        val text = when {
            isClicking -> T.a.notiRunningSub
            else -> T.a.notiIdleSub
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_target)
            .setContentIntent(openIntent)
            .setOngoing(true)

        if (isClicking) {
            builder.addAction(R.drawable.ic_pause, T.a.notiStop, stopIntent)
        }
        builder.addAction(R.drawable.ic_close, T.a.notiClose, closeIntent)

        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun cancelNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NOTIFICATION_ID)
    }

        // --- Bear Hunter Mode Restored UI ---
    private var bearSetupView: View? = null
    private var bearSetupParams: WindowManager.LayoutParams? = null
    // 쓸 부대 표시(번호별). 개수만큼 만들어 각자 깃발 위에 놓는다.
    private val troopMarkers = ArrayList<android.widget.TextView>()
    private val troopMarkerParams = ArrayList<WindowManager.LayoutParams>()
    private var troopCountSetting = 1
    private var troopCountLabel: android.widget.TextView? = null

    private var hunterFireView: View? = null

    /** 곰 사냥 발사. 과녁이 출정 버튼 위에 떠 있어서, 투과시키지 않으면 클릭을 과녁이 받아 게임에 닿지 않는다. */
    private fun fireHunter(repeatCount: Int, autoWatch: Boolean = false): Boolean {
        val count = HunterModeManager.troops.size
        val firedIdx = HunterTroops.current(HunterModeManager.nextTroop, count)
        val fired = HunterModeManager.fire(this, repeatCount,
            beforeTap = { setTargetTouchable(false) },
            afterTap = { setTargetTouchable(true) },
            // 진동은 버튼을 누를 때가 아니라 실제로 누르는 때: 부대는 짧게 한 번, 출정은 길게 한 번.
            // 막힌 누름은 떨리지 않는다(발사되지 않은 것).
            onTroopTap = { vibrate(HUNTER_BUZZ_TROOP_MS) },
            onMarchTap = { vibrate(HUNTER_BUZZ_MARCH_MS) },
            autoWatch = autoWatch,
            showToast = !autoWatch)
        if (fired && count > 1) showFiredOnButton(firedIdx)
        return fired
    }

    private val hunterFireColor = "#E610B981"
    private val hunterStandbyColor = "#E6334155"
    private val hunterManualColor = "#E63B82F6"
    private var hunterLabelReset: Runnable? = null

    private var hunterWatchState = HunterAutoWatcher.State.IDLE
    private var hunterFiredAtMs = 0L
    private var hunterManualStartedAtMs = 0L
    private var hunterManualSawMarch = false
    private var hunterWatchRetried = false
    private var hunterWatchPending = false
    private var hunterWatchPendingSinceMs = 0L
    private var hunterScreenshotErrors = 0

    private val hunterWatchRunnable = object : Runnable {
        override fun run() {
            if (hunterWatchState == HunterAutoWatcher.State.IDLE || !HunterModeManager.isHunterModeEnabled) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                stopHunterWatch()
                showToast(T.x.hunterWatchNeedR)
                return
            }
            val nowMs = System.currentTimeMillis()
            if (hunterWatchPending && nowMs - hunterWatchPendingSinceMs < 2500L) {
                mainHandler.postDelayed(this, HunterAutoWatcher.WATCH_INTERVAL_MS)
                return
            }
            hunterWatchPending = true
            hunterWatchPendingSinceMs = nowMs
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        hunterWatchPending = false
                        hunterScreenshotErrors = 0
                        val buf = screenshot.hardwareBuffer
                        val bmp = try {
                            android.graphics.Bitmap.wrapHardwareBuffer(buf, screenshot.colorSpace)
                                ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        } catch (_: Exception) { null }
                        try { buf.close() } catch (_: Exception) { }
                        var nextDelayMs = HunterAutoWatcher.WATCH_INTERVAL_MS
                        if (bmp != null) {
                            try {
                                nextDelayMs = onHunterWatchFrame(bmp)
                            } finally {
                                bmp.recycle()
                            }
                        }
                        if (nextDelayMs > 0L) scheduleHunterWatch(nextDelayMs)
                    }

                    override fun onFailure(errorCode: Int) {
                        hunterWatchPending = false
                        // OS 최소 간격(333ms) 초과는 정상 재시도, 그 외 오류가 연속되면 사용자에게 알린다.
                        if (errorCode != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            hunterScreenshotErrors++
                            if (hunterScreenshotErrors == 5) {
                                Log.w(TAG, "감시 스크린샷 연속 실패 code=$errorCode")
                            }
                        }
                        scheduleHunterWatch(360L)
                    }
                }
            )
        }
    }

    private fun scheduleHunterWatch(delayMs: Long) {
        mainHandler.removeCallbacks(hunterWatchRunnable)
        if (hunterWatchState != HunterAutoWatcher.State.IDLE && HunterModeManager.isHunterModeEnabled) {
            mainHandler.postDelayed(hunterWatchRunnable, delayMs)
        }
    }

    /** 한 프레임을 검사하고 다음 스크린샷까지 기다릴 시간(ms)을 돌려준다. 0이면 감시 종료. */
    private fun onHunterWatchFrame(bmp: android.graphics.Bitmap): Long {
        val marchVisible = HunterAutoWatcher.isMarchScreen(
            bmp,
            HunterModeManager.dispatchX,
            HunterModeManager.dispatchY,
            density = resources.displayMetrics.density,
        )
        val now = System.currentTimeMillis()
        when (hunterWatchState) {
            HunterAutoWatcher.State.IDLE -> return 0L
            HunterAutoWatcher.State.WATCHING -> {
                if (marchVisible) {
                    if (fireHunter(0, autoWatch = true)) {
                        hunterFiredAtMs = now
                        hunterWatchRetried = false
                        hunterWatchState = HunterAutoWatcher.State.COOLDOWN
                        // 부대·출정 제스처가 끝날 때까지 스크린샷이 겹치지 않게 잠시 쉰다.
                        return HunterModeManager.autoWatchFireDurationMs() + 250L
                    }
                } else if (HunterAutoWatcher.isRallyStartPopup(bmp)) {
                    // 내가 직접 집결을 열 때 뜨는 '집결 시작(5분/10분)' 창을 감지하면 이번 1회만 수동으로 두고 출정 후 자동 복귀한다.
                    vibrate(35)
                    hunterManualStartedAtMs = now
                    hunterManualSawMarch = false
                    hunterWatchState = HunterAutoWatcher.State.MANUAL_ONCE
                    updateHunterFireLabel()
                    showToast(T.x.hunterWatchPausedForRally)
                }
            }
            HunterAutoWatcher.State.MANUAL_ONCE -> {
                if (marchVisible) {
                    hunterManualSawMarch = true
                } else if (hunterManualSawMarch || now - hunterManualStartedAtMs >= HunterAutoWatcher.MANUAL_ONCE_TIMEOUT_MS) {
                    // 내 집결 출정이 끝나 창이 닫혔거나(또는 집결 시작을 취소한 뒤 시간이 지나면) 자동으로 감시 복귀한다.
                    hunterManualSawMarch = false
                    hunterWatchState = HunterAutoWatcher.State.WATCHING
                    updateHunterFireLabel()
                }
            }
            HunterAutoWatcher.State.COOLDOWN -> {
                val elapsed = now - hunterFiredAtMs
                val fireDurationMs = HunterModeManager.autoWatchFireDurationMs()
                if (HunterAutoWatcher.isCooldownDone(marchVisible, elapsed)) {
                    hunterWatchRetried = false
                    hunterWatchState = HunterAutoWatcher.State.WATCHING
                } else if (HunterAutoWatcher.shouldRetryMarch(marchVisible, elapsed, hunterWatchRetried, fireDurationMs)) {
                    hunterWatchRetried = true
                    HunterModeManager.tapMarchOnly(
                        this,
                        beforeTap = { setTargetTouchable(false) },
                        afterTap = { setTargetTouchable(true) },
                        onMarchTap = { vibrate(HUNTER_BUZZ_MARCH_MS) },
                    )
                    return 450L
                }
            }
        }
        return HunterAutoWatcher.WATCH_INTERVAL_MS
    }

    private fun toggleHunterWatch() {
        if (hunterWatchState != HunterAutoWatcher.State.IDLE) {
            vibrate(20)
            stopHunterWatch()
        } else {
            if (!HunterModeManager.hasTargets) {
                showToast(T.x.hunterSaveFirst)
                return
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                showToast(T.x.hunterWatchNeedR)
                return
            }
            vibrate(25)
            // 감시 중에는 과녁이 출정 버튼 픽셀을 가리지 않도록 잠시 숨긴다.
            targetView?.visibility = View.INVISIBLE
            hunterScreenshotErrors = 0
            hunterWatchRetried = false
            hunterManualSawMarch = false
            hunterWatchState = HunterAutoWatcher.State.WATCHING
            updateHunterFireLabel()
            scheduleHunterWatch(50L)
        }
    }

    private fun stopHunterWatch() {
        hunterWatchState = HunterAutoWatcher.State.IDLE
        hunterWatchPending = false
        hunterWatchPendingSinceMs = 0L
        hunterWatchRetried = false
        hunterManualSawMarch = false
        hunterScreenshotErrors = 0
        mainHandler.removeCallbacks(hunterWatchRunnable)
        targetView?.visibility = if (isTargetVisible) View.VISIBLE else View.GONE
        updateHunterFireLabel()
    }

    /**
     * '헌터 위치 저장' 직후 토스트·설정창·과녁이 모두 사라진 깨끗한 화면에서
     * 실제 '출정' 버튼 영역의 9개 색 샘플을 찍어 저장한 뒤 저장 완료 알림을 띄운다.
     */
    private fun captureMarchButtonColor(dx: Int, dy: Int, troopCount: Int, attemptsLeft: Int = 3, delayMs: Long = 260L) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showToast(T.x.hunterSaved(troopCount))
            return
        }
        val tv = targetView
        val wasVisible = isTargetVisible
        if (tv != null && wasVisible) tv.visibility = View.INVISIBLE
        mainHandler.postDelayed({
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        if (tv != null && wasVisible) tv.visibility = if (isTargetVisible) View.VISIBLE else View.GONE
                        val buf = screenshot.hardwareBuffer
                        val bmp = try {
                            android.graphics.Bitmap.wrapHardwareBuffer(buf, screenshot.colorSpace)
                                ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        } catch (_: Exception) { null }
                        try { buf.close() } catch (_: Exception) { }
                        var saved = false
                        if (bmp != null) {
                            try {
                                val samples = HunterAutoWatcher.sampleColors(
                                    bmp, dx, dy, density = resources.displayMetrics.density,
                                )
                                if (samples.isNotEmpty()) {
                                    HunterModeManager.setMarchSamples(this@AutoClickService, samples)
                                    saved = true
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                        if (saved || !HunterModeManager.autoWatchEnabled) {
                            showToast(T.x.hunterSaved(troopCount))
                        } else {
                            showToast(T.x.hunterWatchNeedColor)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (attemptsLeft > 1) {
                            captureMarchButtonColor(dx, dy, troopCount, attemptsLeft - 1, delayMs = 400L)
                        } else {
                            if (tv != null && wasVisible) tv.visibility = if (isTargetVisible) View.VISIBLE else View.GONE
                            showToast(if (HunterModeManager.autoWatchEnabled) T.x.hunterWatchNeedColor else T.x.hunterSaved(troopCount))
                        }
                    }
                }
            )
        }, delayMs)
    }

    /** 발사 버튼의 글자를 지금 상태에 맞춘다: 반자동이면 대기/감시중/수동, 수동이면 다음에 나갈 부대 번호. */
    private fun updateHunterFireLabel() {
        val v = hunterFireView as? android.widget.TextView ?: return
        hunterLabelReset?.let { mainHandler.removeCallbacks(it) }
        hunterLabelReset = null
        if (HunterModeManager.autoWatchEnabled) {
            val (label, color) = when (hunterWatchState) {
                HunterAutoWatcher.State.IDLE -> T.x.hunterWatchStandby to hunterStandbyColor
                HunterAutoWatcher.State.MANUAL_ONCE -> T.x.hunterWatchManualOnce to hunterManualColor
                HunterAutoWatcher.State.WATCHING, HunterAutoWatcher.State.COOLDOWN -> T.x.hunterWatchActive to hunterFireColor
            }
            v.text = label
            (v.background as? android.graphics.drawable.GradientDrawable)?.setColor(Color.parseColor(color))
        } else {
            v.text = HunterTroops.fireLabel(HunterModeManager.nextTroop, HunterModeManager.troops.size)
            (v.background as? android.graphics.drawable.GradientDrawable)?.setColor(Color.parseColor(hunterFireColor))
        }
    }

    /** 누른 직후 1초쯤: 방금 나간 부대 번호를 다른 색으로 보여 주고, 그 뒤 다음 번호로 돌아간다. */
    private fun showFiredOnButton(firedIdx: Int) {
        val v = hunterFireView as? android.widget.TextView ?: return
        hunterLabelReset?.let { mainHandler.removeCallbacks(it) }
        v.text = HunterTroops.firedLabel(firedIdx)
        (v.background as? android.graphics.drawable.GradientDrawable)?.setColor(Color.parseColor("#E6F59E0B"))
        val reset = Runnable { hunterLabelReset = null; updateHunterFireLabel() }
        hunterLabelReset = reset
        mainHandler.postDelayed(reset, 1000L)
    }

    // --- 초 단위 시계 (플로팅 바의 시계 버튼으로 켜고 끈다) ---
    private var clockView: android.widget.TextView? = null
    private var clockUtc = false
    private val clockTick = object : Runnable {
        override fun run() {
            val v = clockView ?: return
            val now = System.currentTimeMillis()
            v.text = ClockText.format(now, java.util.TimeZone.getDefault(), clockUtc)
            mainHandler.postDelayed(this, ClockText.delayToNextSecond(now))
        }
    }

    private fun refreshClockIcon() {
        setButtonInverted(
            controlView?.findViewById(R.id.btnClock),
            active = clockView != null,
            activeBg = "#2563EB",
            idleColor = "#CBD5E1"
        )
    }

    private fun toggleClock() {
        if (clockView != null) hideClock() else showClock()
    }

    /** 시계 창: 끌어서 옮기고, 눌러서 내 폰 시각 ↔ UTC(게임 화면의 시각)를 바꾼다. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun showClock() {
        if (clockView != null) return
        val wm = windowManager ?: return
        val dp = resources.displayMetrics.density
        val v = android.widget.TextView(this).apply {
            // 게임 화면의 남은 시간 글자와 비슷하게(조금 크게): 바탕 없이 흰 굵은 글자에 진한 그림자를 둘러 어느 화면에서도 읽힌다.
            // 숫자 폭을 고르게 해(tnum) 초가 바뀌어도 글자가 흔들리지 않는다.
            textSize = 16f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setTextColor(Color.WHITE)
            setShadowLayer(3 * dp, 0f, 1 * dp, Color.parseColor("#E6000000"))
            gravity = android.view.Gravity.CENTER
            // 바탕은 없지만 끌어 옮기기 쉽게 누를 자리는 넉넉히 둔다
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            background = null
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = android.view.Gravity.TOP or android.view.Gravity.START; 
            // 마지막으로 두었던 자리에서 연다. 화면이 달라졌을 수 있으니(폴드 접기 등) 화면 안으로 당긴다.
            val prefs = getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)
            val dm = resources.displayMetrics
            x = prefs.getInt("clock_x", (90 * dp).toInt()).coerceIn(0, Math.max(0, dm.widthPixels - (80 * dp).toInt()))
            y = prefs.getInt("clock_y", (40 * dp).toInt()).coerceIn(0, Math.max(0, dm.heightPixels - (40 * dp).toInt()))
        }
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; moved = false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx; val dy = e.rawY - ty
                    if (moved || Math.abs(dx) > 12 * dp || Math.abs(dy) > 12 * dp) {
                        moved = true
                        lp.x = sx + dx.toInt(); lp.y = sy + dy.toInt()
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
                    }
                }
                android.view.MotionEvent.ACTION_UP -> if (moved) {
                    // 옮긴 자리를 기억해 다음에 켤 때 그 자리에서 연다
                    getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE).edit()
                        .putInt("clock_x", lp.x).putInt("clock_y", lp.y).apply()
                } else {
                    clockUtc = !clockUtc
                    v.text = ClockText.format(System.currentTimeMillis(), java.util.TimeZone.getDefault(), clockUtc)
                }
            }
            true
        }
        try {
            wm.addView(v, lp); clockView = v
            mainHandler.removeCallbacks(clockTick); clockTick.run()
            refreshClockIcon()
        } catch (e: Exception) { Log.w(TAG, "시계 추가 실패", e) }
    }

    private fun hideClock() {
        mainHandler.removeCallbacks(clockTick)
        clockView?.let { try { windowManager?.removeView(it) } catch (_: Exception) { } }
        clockView = null
        refreshClockIcon()
    }

    /** 곰 사냥 화면 발사 버튼(발사는 이 버튼으로만 한다). 눌러서 발사, 끌어서 이동한다. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun showHunterFireButton() {
        if (hunterFireView != null) return
        val wm = windowManager ?: return
        val dp = resources.displayMetrics.density
        val v = android.widget.TextView(this).apply {
            textSize = 11f
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.parseColor(hunterFireColor))
            }
        }
        this.hunterFireView = v
        updateHunterFireLabel()
        val size = (56 * dp).toInt()
        val lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            // 마지막으로 두었던 자리에서 연다. 화면이 달라졌을 수 있으니(폴드 접기 등) 화면 안으로 당긴다.
            val prefs = getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)
            val dm = resources.displayMetrics
            x = prefs.getInt("hunter_fire_x", (12 * dp).toInt()).coerceIn(0, Math.max(0, dm.widthPixels - size))
            y = prefs.getInt("hunter_fire_y", (220 * dp).toInt()).coerceIn(0, Math.max(0, dm.heightPixels - size))
        }
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; moved = false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx; val dy = e.rawY - ty
                    if (moved || Math.abs(dx) > 12 * dp || Math.abs(dy) > 12 * dp) {
                        moved = true
                        lp.x = sx + dx.toInt(); lp.y = sy + dy.toInt()
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
                    }
                }
                android.view.MotionEvent.ACTION_UP -> if (moved) {
                    // 옮긴 자리를 기억해 다음에 켤 때 그 자리에서 연다
                    getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE).edit()
                        .putInt("hunter_fire_x", lp.x).putInt("hunter_fire_y", lp.y).apply()
                } else if (HunterModeManager.autoWatchEnabled) {
                    toggleHunterWatch()
                } else fireHunter(0)
            }
            true
        }
        try { wm.addView(v, lp); hunterFireView = v } catch (e: Exception) { Log.w(TAG, "헌터 발사 버튼 추가 실패", e) }
    }

    private fun hideHunterFireButton() {
        stopHunterWatch()
        hunterLabelReset?.let { mainHandler.removeCallbacks(it) }
        hunterLabelReset = null
        hunterFireView?.let { try { windowManager?.removeView(it) } catch (_: Exception) { } }
        hunterFireView = null
    }

    private fun toggleBearMode() {
        HunterModeManager.isHunterModeEnabled = !HunterModeManager.isHunterModeEnabled
        if (HunterModeManager.isHunterModeEnabled) {
            sequenceUi.deactivate() // 헌터와 순서 클릭·숨은그림찾기는 한 번에 하나만
            hiddenObjUi.deactivate()
            HunterModeManager.resetSequence() // 켤 때마다 1번 부대부터
            showHunterFireButton()
            if (HunterModeManager.hasTargets) {
                showToast(T.x.hunterOnToast)
            } else {
                showToast(T.x.hunterNeedPos)
                showBearSetupUi()
            }
        } else {
            showToast(T.x.hunterOff)
            hideBearSetupUi()
            hideHunterFireButton()
        }
        refreshModeIcon()
    }

    /** 화면 위에 떠 있는 뷰의 중심을 화면 픽셀 좌표로 구한다. */
    private fun centerOnScreen(v: View?): Pair<Int, Int>? {
        v ?: return null
        if (v.width == 0 || v.height == 0) return null
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Pair(loc[0] + v.width / 2, loc[1] + v.height / 2)
    }

    private fun showBearSetupUi() {
        troopCountSetting = HunterTroops.clampCount(HunterModeManager.troops.size)
        if (bearSetupView == null) {
            val ctx = this
            val dp = resources.displayMetrics.density
            fun px(v: Int) = (v * dp).toInt()
            fun round(color: String, radiusDp: Int, stroke: String? = null) = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor(color)); cornerRadius = radiusDp * dp
                if (stroke != null) setStroke(Math.max(1, (1.5f * dp).toInt()), Color.parseColor(stroke))
            }
            val wrap = android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            val match = android.widget.LinearLayout.LayoutParams.MATCH_PARENT
            // 다른 어두운 창(연타 세부 설정)과 같은 모양: 둥근 모서리, 끌어서 옮기기, ✕로 저장 없이 닫기.
            val root = RallyDragLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                background = round("#121A2C", 20, "#334155")
                setPadding(px(16), px(12), px(16), px(16))

                addView(View(ctx).apply { background = round("#475569", 2) },
                    android.widget.LinearLayout.LayoutParams(px(40), px(4)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
                addView(android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(android.widget.TextView(ctx).apply {
                        text = T.x.hunterSetupTitle
                        setTextColor(Color.parseColor("#F1F5F9"))
                        textSize = 16f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    }, android.widget.LinearLayout.LayoutParams(0, wrap, 1f))
                    addView(android.widget.TextView(ctx).apply {
                        text = "✕"
                        contentDescription = T.s.close
                        setTextColor(Color.parseColor("#CBD5E1"))
                        textSize = 13f
                        gravity = android.view.Gravity.CENTER
                        background = round("#2A3447", 15)
                        setOnClickListener { hideBearSetupUi() }
                    }, android.widget.LinearLayout.LayoutParams(px(30), px(30)))
                }, android.widget.LinearLayout.LayoutParams(match, px(32)).apply { topMargin = px(6) })

                addView(android.widget.TextView(ctx).apply {
                    text = T.x.hunterSetupHelp
                    setTextColor(Color.parseColor("#A9B4C7"))
                    textSize = 12f
                }, android.widget.LinearLayout.LayoutParams(match, wrap).apply { topMargin = px(8) })

                addView(android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(android.widget.TextView(ctx).apply {
                        text = T.x.troopCount
                        setTextColor(Color.parseColor("#F1F5F9"))
                        textSize = 14f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    }, android.widget.LinearLayout.LayoutParams(0, wrap, 1f))
                    fun stepButton(label: String, desc: String, delta: Int) = android.widget.TextView(ctx).apply {
                        text = label
                        contentDescription = desc
                        setTextColor(Color.parseColor("#F1F5F9"))
                        textSize = 20f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        gravity = android.view.Gravity.CENTER
                        background = round("#0B1220", 22, "#475569")
                        setOnClickListener {
                            troopCountSetting = HunterTroops.clampCount(troopCountSetting + delta)
                            syncTroopMarkers()
                        }
                    }
                    addView(stepButton("−", T.x.troopFewer, -1), android.widget.LinearLayout.LayoutParams(px(44), px(44)))
                    val countText = android.widget.TextView(ctx).apply {
                        setTextColor(Color.parseColor("#F1F5F9"))
                        textSize = 16f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        gravity = android.view.Gravity.CENTER
                    }
                    troopCountLabel = countText
                    addView(countText, android.widget.LinearLayout.LayoutParams(px(56), wrap))
                    addView(stepButton("+", T.x.troopMore, 1), android.widget.LinearLayout.LayoutParams(px(44), px(44)))
                }, android.widget.LinearLayout.LayoutParams(match, px(44)).apply { topMargin = px(12) })

                // 발사 시간 두 줄: 누르면 바로 저장되고 다음 발사부터 적용된다(위치 저장과 따로).
                addView(View(ctx).apply { setBackgroundColor(Color.parseColor("#2A3653")) },
                    android.widget.LinearLayout.LayoutParams(match, Math.max(1, px(1))).apply { topMargin = px(14) })
                fun timingRow(title: String, sub: String, read: () -> Long, write: (Long) -> Unit) = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(android.widget.LinearLayout(ctx).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        addView(android.widget.TextView(ctx).apply {
                            text = title
                            setTextColor(Color.parseColor("#F1F5F9"))
                            textSize = 14f
                            typeface = android.graphics.Typeface.DEFAULT_BOLD
                        })
                        addView(android.widget.TextView(ctx).apply {
                            text = sub
                            setTextColor(Color.parseColor("#8190A8"))
                            textSize = 11f
                        })
                    }, android.widget.LinearLayout.LayoutParams(0, wrap, 1f))
                    val value = android.widget.TextView(ctx).apply {
                        setTextColor(Color.parseColor("#F1F5F9"))
                        textSize = 16f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        gravity = android.view.Gravity.CENTER
                        text = T.a.secs(HunterTiming.label(read()))
                    }
                    fun btn(label: String, desc: String, delta: Long) = android.widget.TextView(ctx).apply {
                        text = label
                        contentDescription = desc
                        setTextColor(Color.parseColor("#F1F5F9"))
                        textSize = 20f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        gravity = android.view.Gravity.CENTER
                        background = round("#0B1220", 22, "#475569")
                        setOnClickListener {
                            write(read() + delta)
                            value.text = T.a.secs(HunterTiming.label(read()))
                        }
                    }
                    addView(btn("−", T.x.hunterReadyShorter, -HunterTiming.STEP_MS), android.widget.LinearLayout.LayoutParams(px(44), px(44)))
                    addView(value, android.widget.LinearLayout.LayoutParams(px(64), wrap))
                    addView(btn("+", T.x.hunterReadyLonger, HunterTiming.STEP_MS), android.widget.LinearLayout.LayoutParams(px(44), px(44)))
                }
                addView(timingRow(T.x.hunterReadyTitle, T.x.hunterReadySub,
                    { HunterModeManager.timing.readyMs },
                    { HunterModeManager.setTiming(ctx, HunterModeManager.timing.copy(readyMs = it)) }),
                    android.widget.LinearLayout.LayoutParams(match, wrap).apply { topMargin = px(12) })
                addView(timingRow(T.x.hunterGapTitle, T.x.hunterGapSub,
                    { HunterModeManager.timing.gapMs },
                    { HunterModeManager.setTiming(ctx, HunterModeManager.timing.copy(gapMs = it)) }),
                    android.widget.LinearLayout.LayoutParams(match, wrap).apply { topMargin = px(12) })

                // 반자동(창 뜨면 자동 출정) 스위치 줄
                addView(android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(android.widget.LinearLayout(ctx).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        addView(android.widget.TextView(ctx).apply {
                            text = T.x.hunterAutoTitle
                            setTextColor(Color.parseColor("#F1F5F9"))
                            textSize = 14f
                            typeface = android.graphics.Typeface.DEFAULT_BOLD
                        })
                        addView(android.widget.TextView(ctx).apply {
                            text = T.x.hunterAutoSub
                            setTextColor(Color.parseColor("#8190A8"))
                            textSize = 11f
                        })
                    }, android.widget.LinearLayout.LayoutParams(0, wrap, 1f))
                    lateinit var pill: android.widget.TextView
                    fun paintPill() {
                        val on = HunterModeManager.autoWatchEnabled
                        pill.text = if (on) T.x.on else "OFF"
                        pill.setTextColor(Color.WHITE)
                        pill.background = round(if (on) "#10B981" else "#334155", 16)
                    }
                    pill = android.widget.TextView(ctx).apply {
                        textSize = 12f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        gravity = android.view.Gravity.CENTER
                        setOnClickListener {
                            val next = !HunterModeManager.autoWatchEnabled
                            if (next && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                                showToast(T.x.hunterWatchNeedR)
                                return@setOnClickListener
                            }
                            HunterModeManager.setAutoWatch(ctx, next)
                            if (!next) stopHunterWatch() else updateHunterFireLabel()
                            paintPill()
                        }
                    }
                    paintPill()
                    addView(pill, android.widget.LinearLayout.LayoutParams(px(64), px(34)))
                }, android.widget.LinearLayout.LayoutParams(match, wrap).apply { topMargin = px(12) })

                addView(android.widget.TextView(ctx).apply {
                    text = T.x.hunterSave
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = android.view.Gravity.CENTER
                    background = round("#3B82F6", 14)
                    setOnClickListener {
                        val points = troopMarkers.map { centerOnScreen(it) }
                        val dispatch = centerOnScreen(targetView)
                        if (points.isEmpty() || points.any { it == null } || dispatch == null) {
                            showToast(T.x.hunterReadFailed)
                            return@setOnClickListener
                        }
                        HunterModeManager.troops = points.map { TroopPoint(it!!.first, it.second) }
                        HunterModeManager.dispatchX = dispatch.first
                        HunterModeManager.dispatchY = dispatch.second
                        HunterModeManager.saveSettings(ctx, showToast = false)
                        hideBearSetupUi()
                        updateHunterFireLabel() // 부대 수가 바뀌었을 수 있다
                        captureMarchButtonColor(dispatch.first, dispatch.second, points.size)
                    }
                }, android.widget.LinearLayout.LayoutParams(match, px(48)).apply { topMargin = px(12) })
            }
            bearSetupView = root

            val params = WindowManager.LayoutParams(
                px(320),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = android.view.Gravity.CENTER }
            bearSetupParams = params
            // 창을 끌어서 옮긴다(출정 버튼을 가리면 비켜 놓는다). 화면 밖으로는 나가지 않는다.
            var sx = 0; var sy = 0
            root.onDragStart = { sx = params.x; sy = params.y }
            root.onDragMove = { dx, dy ->
                val dm = resources.displayMetrics
                val (x, y) = OverlayDragBounds.centered(sx + dx.toInt(), sy + dy.toInt(), dm.widthPixels, dm.heightPixels, root.width, root.height)
                params.x = x; params.y = y
                try { windowManager?.updateViewLayout(root, params) } catch (_: Exception) { }
            }
        }
        // 열 때마다 화면 아래쪽에서 시작한다(가운데 기준이라 아래로 화면 높이의 1/4).
        bearSetupParams?.let { it.x = 0; it.y = resources.displayMetrics.heightPixels / 4 }

        try { windowManager?.addView(bearSetupView, bearSetupParams) } catch (e: Exception) {}

        syncTroopMarkers()

        if (!isTargetVisible) {
            toggleTargetVisibility()
        }
        // 과녁도 저장해 둔 출정 위치에서 시작한다. 닫을 때 원래 자리로 되돌린다(과녁은 집결·연타와 같이 쓴다).
        val tv = targetView
        val tp = targetParams
        if (tv != null && tp != null && bearTargetBackup == null && (HunterModeManager.dispatchX != 0 || HunterModeManager.dispatchY != 0)) {
            bearTargetBackup = Pair(tp.x, tp.y)
            placeCenterAt(tv, tp, HunterModeManager.dispatchX, HunterModeManager.dispatchY)
        }
    }

    /** 위치 잡는 동안 옮겨 둔 과녁의 원래 자리. 위치 잡는 화면이 닫혀 있으면 null. */
    private var bearTargetBackup: Pair<Int, Int>? = null

    /** 떠 있는 표시의 가운데가 화면 좌표 ([cx], [cy])에 오도록 옮긴다. 아직 그려지지 않았으면 잠깐 뒤에 다시 해 본다. */
    private fun placeCenterAt(view: View, params: WindowManager.LayoutParams, cx: Int, cy: Int, triesLeft: Int = 5) {
        view.post {
            if (view.width == 0 || view.height == 0) {
                if (triesLeft > 0) mainHandler.postDelayed({ placeCenterAt(view, params, cx, cy, triesLeft - 1) }, 50L)
                return@post
            }
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            params.x = HunterTroops.topLeftFor(cx, view.width, loc[0] - params.x)
            params.y = HunterTroops.topLeftFor(cy, view.height, loc[1] - params.y)
            try { windowManager?.updateViewLayout(view, params) } catch (e: Exception) {}
        }
    }

    /** 부대 표시를 [troopCountSetting]개에 맞춘다. 이미 있는 표시는 위치를 그대로 둔다. */
    private fun syncTroopMarkers() {
        val wm = windowManager ?: return
        val dp = resources.displayMetrics.density
        while (troopMarkers.size > troopCountSetting) {
            val i = troopMarkers.size - 1
            try { wm.removeView(troopMarkers[i]) } catch (e: Exception) {}
            troopMarkers.removeAt(i)
            troopMarkerParams.removeAt(i)
        }
        while (troopMarkers.size < troopCountSetting) {
            val i = troopMarkers.size
            // 게임 속 깃발 아이콘보다 작아야 서로 겹치지 않는다. 가운데 점이 눌릴 위치다.
            val size = (30 * dp).toInt()
            val marker = android.widget.TextView(this).apply {
                text = "${i + 1}"
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.parseColor("#CC10B981"))
                    setStroke((2 * dp).toInt(), Color.WHITE)
                }
            }
            val lp = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                x = (40 * dp).toInt()
                y = ((100 + i * 36) * dp).toInt()
            }
            setupDrag(marker, lp)
            try { wm.addView(marker, lp) } catch (e: Exception) {}
            troopMarkers.add(marker)
            troopMarkerParams.add(lp)
            // 저장해 둔 부대 위치가 있으면 그 자리에서 시작한다(다시 열 때마다 기본 자리로 돌아가 보이던 문제).
            HunterModeManager.troops.getOrNull(i)?.let { saved -> placeCenterAt(marker, lp, saved.x, saved.y) }
        }
        troopCountLabel?.text = T.a.countN(troopCountSetting)
    }

    private fun hideBearSetupUi() {
        try { windowManager?.removeView(bearSetupView) } catch (e: Exception) {}
        troopMarkers.forEach { try { windowManager?.removeView(it) } catch (e: Exception) {} }
        troopMarkers.clear()
        troopMarkerParams.clear()
        // 위치를 잡느라 옮겼던 과녁을 원래 자리로 되돌린다.
        bearTargetBackup?.let { (x, y) ->
            bearTargetBackup = null
            val tv = targetView
            val tp = targetParams
            if (tv != null && tp != null) {
                tp.x = x; tp.y = y
                try { windowManager?.updateViewLayout(tv, tp) } catch (e: Exception) {}
            }
        }
    }

    private fun setupDrag(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager?.updateViewLayout(view, params)
                    true
                }
                else -> false
            }
        }
    }
    // --- End Bear Hunter Mode Restored UI ---

    private fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate(durationMs: Long) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vibratorManager.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                vibrator.vibrate(durationMs)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Vibration failed: ${e.message}")
        }
    }

}


















