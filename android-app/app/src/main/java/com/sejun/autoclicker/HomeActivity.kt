package com.sejun.autoclicker

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.sejun.autoclicker.databinding.ActivityMainBinding

class HomeActivity : AppCompatActivity() {
    private fun checkAppVersion() {
        Thread {
            try {
                val url = java.net.URL("https://autoclicker-6f8d7-default-rtdb.asia-southeast1.firebasedatabase.app/appInfo.json")
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 3000
                if (conn.responseCode == 200) {
                    val res = conn.inputStream.bufferedReader().readText()
                    if (res != "null") {
                        val json = org.json.JSONObject(res)
                        val latestVersion = json.optInt("latestVersionCode", packageManager.getPackageInfo(packageName, 0).versionCode)
                        val downloadUrl = json.optString("downloadUrl", "")
                        if (latestVersion > packageManager.getPackageInfo(packageName, 0).versionCode && downloadUrl.isNotEmpty()) {
                            runOnUiThread {
                                showUpdateDialog(downloadUrl)
                            }
                        }
                    }
                }
            } catch (e: Exception) {}
        }.start()
    }

    private fun showUpdateDialog(url: String) {
        // 중복 방지
        if (isFinishing) return
        SheetDialog(
            this, T.a.updTitle,
            T.a.updBody,
            cancelable = false
        ).actions(
            SheetDialog.act(T.a.later),
            SheetDialog.act(T.a.download, SheetDialog.Kind.PRIMARY) {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            }
        ).show()
    }

    private lateinit var binding: ActivityMainBinding
    private val hub by lazy {
        RallyHub(this) {
            updateAuthUI()
            updateServiceState()
            updateRallyInfoCard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        T.use(this) // 폰(또는 이 앱)의 언어에 맞춘 글자 표
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 구글 플레이 필수 심사 요건: 접근성 API 사용 사전 고지 팝업
        ProminentDisclosureDialog.showIfNeeded(
            context = this,
            onAgreed = {
                // 정상 진행
            },
            onDeclined = {
                finish() // 거절 시 종료
            }
        )

        setupListeners()

    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        T.use(this)
        checkAppVersion()
        hub.verifyServerAdmin()
        updateAuthUI()
        updateRallyInfoCard()
        updatePermissionStates()
        updateServiceState()
        bindServiceCallbacks()
        if (intent?.getBooleanExtra(EXTRA_OPEN_HIDDEN_OBJ, false) == true) {
            intent.removeExtra(EXTRA_OPEN_HIDDEN_OBJ)
            hub.showHiddenObjectSettingsDialog()
        }
    }

    override fun onPause() {
        super.onPause()
        AutoClickService.instance?.onStatusChanged = null
        AutoClickService.instance?.onOverlaysVisibilityChanged = null
    }

    private fun bindServiceCallbacks() {
        val service = AutoClickService.instance ?: return
        service.onStatusChanged = {
            runOnUiThread {
                updateServiceState()
            }
        }
        service.onOverlaysVisibilityChanged = {
            runOnUiThread {
                updateServiceState()
            }
        }
    }

    private fun setupListeners() {
        setupRoomCard()

        // 회원 인증 관리 버튼
        binding.btnAuthAction.setOnClickListener {
            when {
                // 일반 화면 미리보기에서는 일반 사용자와 똑같이 움직인다(개발자가 인증·대표 신청 화면을 시험해 볼 수 있게)
                PreferencesHelper.isUserView(this) ->
                    if (hub.roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null) != null) hub.openRepRequest() else hub.showVerificationDialog()
                PreferencesHelper.isAdminMode(this) -> hub.showAdminMenu()
                PreferencesHelper.isRosterAdmin(this) -> hub.enterFromRoster(askCodeIfNot = true)
                hub.roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null) != null -> hub.openRepRequest()
                else -> hub.showVerificationDialog()
            }
        }

        // 연타 설정 바꾸기: 앱의 다른 창처럼 밝은 아래 창으로 연다(값은 게임 위 설정 창과 같은 곳에 저장한다)
        binding.cardClickSettings.setOnClickListener { showClickSettingsSheet() }

        binding.btnManual.setOnClickListener { ManualActivity.open(this) }
        // 상단 지휘관 설정 아이콘
        binding.btnAdminIcon.setOnClickListener {
            // 이미 지휘관이면 로그인 창을 다시 띄우지 않고 관리 메뉴를 연다. 일반 화면 미리보기에서는 일반 사용자처럼 로그인 창을 보여 준다.
            if (PreferencesHelper.isAdminMode(this) && !PreferencesHelper.isUserView(this)) hub.showAdminMenu() else hub.showAdminLoginDialog()
        }

        // 지휘관으로 등록된 기기: 한 번 눌러 지휘관 ↔ 집결장 화면을 오간다(코드를 다시 받지 않는다)
        // 화면 전환 막대: 지금 화면이 아닌 칸을 누르면 그 화면으로 간다(지휘관은 누를 때마다 서버에 다시 확인한다)
        binding.segUser.setOnClickListener { if (!PreferencesHelper.isUserView(this)) hub.enterUserView() }
        binding.segLeader.setOnClickListener {
            if (PreferencesHelper.isUserView(this)) hub.setUserView(false)
            if (PreferencesHelper.isAdminMode(this)) hub.switchToLeader()
        }
        binding.segAdmin.setOnClickListener {
            if (PreferencesHelper.isUserView(this)) hub.setUserView(false)
            if (!PreferencesHelper.isAdminMode(this)) hub.enterFromRoster(askCodeIfNot = true)
        }

        // 상단 타이틀 5회 연속 탭 시 지휘관 진입 (히든 제스처)
        var titleTapCount = 0
        var lastTitleTapTime = 0L
        binding.tvAppTitle.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastTitleTapTime > 1500L) {
                titleTapCount = 0
            }
            lastTitleTapTime = now
            titleTapCount++
            if (titleTapCount >= 5) {
                titleTapCount = 0
                if (PreferencesHelper.isUserView(this)) return@setOnClickListener
                if (PreferencesHelper.isAdminMode(this)) hub.showAdminMenu() else hub.showAdminLoginDialog()
            }
        }

        // Accessibility Permission Button (Only 1 setting required!)
        binding.btnGrantAccessibility.setOnClickListener {
            openAccessibilitySettings()
        }

        // Emergency Stop Button
        binding.btnEmergencyStop.setOnClickListener {
            val service = AutoClickService.instance
            service?.stopAutoClick()
            Toast.makeText(this, T.a.stoppedNow, Toast.LENGTH_SHORT).show()
            updateServiceState()
        }

        // ⚔️ 집결 동시 착탄 및 그룹 작전 설정 버튼
        binding.btnOpenRallySettings.setOnClickListener {
            if (!PreferencesHelper.hasAccess(this)) {
                Toast.makeText(this, T.a.needAuthToast, Toast.LENGTH_SHORT).show()
                hub.showVerificationDialog()
                return@setOnClickListener
            }

            if (!hasAccessibilityPermission()) {
                Toast.makeText(this, T.a.needSwitch, Toast.LENGTH_LONG).show()
                openAccessibilitySettings()
                return@setOnClickListener
            }

            val service = AutoClickService.instance
            if (service == null) {
                Toast.makeText(this, T.a.notReady, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            if (hub.group() == null) { hub.showGroupSheet(); return@setOnClickListener }
            if ((hub.roomPrefs().getString("cloud_room_number", "") ?: "").isEmpty()) {
                Toast.makeText(this, T.a.joinRoomFirst, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            bindServiceCallbacks()

            if (!service.isOverlaysShowing()) {
                service.showOverlays()
            }
            service.toggleRallyPanel()
            Toast.makeText(this, T.a.panelShown, Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        }

        // Single Smart Toggle Button: [🚀 오토클리커 띄우기] ↔ [✕ 오토클리커 숨기기]
        binding.btnStartService.setOnClickListener {
            if (!hasAccessibilityPermission()) {
                Toast.makeText(this, T.a.needSwitch, Toast.LENGTH_LONG).show()
                openAccessibilitySettings()
                return@setOnClickListener
            }

            val service = AutoClickService.instance
            if (service == null) {
                Toast.makeText(this, T.a.notReady, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            bindServiceCallbacks()

            if (service.isOverlaysShowing()) {
                // 이미 화면에 떠 있으면 숨기기
                service.hideOverlays()
                Toast.makeText(this, T.a.floaterHidden, Toast.LENGTH_SHORT).show()
            } else {
                // 화면에 없으면 띄우기
                service.showOverlays()
                Toast.makeText(this, T.a.floaterShown, Toast.LENGTH_SHORT).show()
                moveTaskToBack(true) // Switch to game immediately
            }
            updateServiceState()
        }
    }

    /**
     * 앱 첫 화면의 연타 설정 창. 게임 위 설정 창과 같은 값을 고치되, 모양은 앱의 다른 창처럼 밝은 아래 창이다.
     * 버튼 투명도는 게임 위 막대에만 쓰이는 값이라 여기에는 두지 않는다.
     */
    private fun showClickSettingsSheet() {
        val sheet = SheetDialog(this, T.a.clickSettings)
        val density = resources.displayMetrics.density
        fun px(v: Int) = (v * density).toInt()
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        fun lp(w: Int, h: Int, weight: Float = 0f, left: Int = 0) = LinearLayout.LayoutParams(w, h, weight).apply { leftMargin = px(left) }
        fun label(text: String, bold: Boolean = false) = TextView(this).apply {
            this.text = text; textSize = if (bold) 15f else 14f
            setTextColor(if (bold) SheetDialog.INK else SheetDialog.SUB)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
        fun numberBox(initial: String, decimal: Boolean = false) = EditText(this).apply {
            setText(initial); gravity = Gravity.CENTER; textSize = 16f; setTextColor(SheetDialog.INK); setTypeface(typeface, Typeface.BOLD)
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            filters = arrayOf(InputFilter.LengthFilter(5)); setSingleLine(true)
            background = sheet.box(SheetDialog.FIELD, 14); setPadding(0, 0, 0, 0)
        }
        /** 가로 한 줄을 만들어 창에 넣는다. */
        fun row(top: Int, vararg views: Pair<View, LinearLayout.LayoutParams>) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), 0, px(4), 0)
            views.forEach { (v, p) -> addView(v, p) }
        }.also { sheet.content.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, wrap).apply { topMargin = px(top) }) }
        /** 고른 칩만 남색으로 채운다. [on]이 -1이면 아무것도 고르지 않은 것. */
        fun paint(pills: List<TextView>, on: Int) = pills.forEachIndexed { i, pill ->
            pill.setTextColor(if (i == on) Color.WHITE else SheetDialog.INK)
            pill.background = sheet.box(if (i == on) SheetDialog.BLUE else SheetDialog.FIELD, 14)
        }

        // 클릭 주기: 초로 적는다. 칩을 누르면 입력 칸에 그 값이 들어간다.
        val etInterval = numberBox(ClickSummary.seconds(PreferencesHelper.getIntervalMs(this)), decimal = true)
        row(6, label(T.a.interval, bold = true) to lp(0, wrap, 1f), etInterval to lp(px(96), px(44)), label(T.a.unitSec) to lp(wrap, wrap, left = 8))
        val presets = listOf(100L to T.a.secs("0.1"), 200L to T.a.secs("0.2"), 500L to T.a.secs("0.5"), 1000L to T.a.secs("1.0"))
        val speedPills = presets.map { (ms, text) -> sheet.pill(text) { etInterval.setText(ClickSummary.seconds(ms)) } }
        sheet.equalRow(*speedPills.toTypedArray())
        fun paintSpeed() = paint(speedPills, presets.indexOfFirst { it.first == ClickSummary.parseSeconds(etInterval.text.toString()) })
        etInterval.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = paintSpeed()
        })
        paintSpeed()

        // 반복 조건: 고른 것에 따라 아래 한 줄이 바뀐다(무한 = 안내, 횟수·시간 = 입력 줄).
        sheet.heading(T.a.repeatCond)
        var mode = PreferencesHelper.getRepeatMode(this)
        val modes = listOf(RepeatMode.INFINITE to T.a.modeInfinite, RepeatMode.COUNT to T.a.modeCount, RepeatMode.TIMER to T.a.modeTimer)
        val modePills = modes.map { (_, text) -> sheet.pill(text) { } }
        sheet.equalRow(*modePills.toTypedArray())
        val infiniteNote = sheet.line(sheet.content, T.a.infiniteNote, small = true, top = 8).apply { setPadding(px(4), 0, px(4), 0) }
        val etCount = numberBox(PreferencesHelper.getRepeatCount(this).toString())
        val countRow = row(8, etCount to lp(px(84), px(44)), label(T.a.unitTimes) to lp(wrap, wrap, left = 8),
            *listOf("50", "100", "300").map { n -> sheet.pill(n) { etCount.setText(n) } to lp(0, px(44), 1f, left = 8) }.toTypedArray())
        val totalSec = PreferencesHelper.getRepeatDurationSec(this)
        val etMin = numberBox((totalSec / 60).toString())
        val etSec = numberBox((totalSec % 60).toString())
        val timerRow = row(8, etMin to lp(px(64), px(44)), label(T.a.unitMin) to lp(wrap, wrap, left = 6),
            etSec to lp(px(64), px(44), left = 8), label(T.a.unitSec) to lp(wrap, wrap, left = 6),
            *listOf(1, 3).map { m -> sheet.pill(T.a.mins(m)) { etMin.setText(m.toString()); etSec.setText("0") } to lp(0, px(44), 1f, left = 8) }.toTypedArray())
        fun showMode() {
            paint(modePills, modes.indexOfFirst { it.first == mode })
            infiniteNote.visibility = if (mode == RepeatMode.INFINITE) View.VISIBLE else View.GONE
            countRow.visibility = if (mode == RepeatMode.COUNT) View.VISIBLE else View.GONE
            timerRow.visibility = if (mode == RepeatMode.TIMER) View.VISIBLE else View.GONE
        }
        modePills.forEachIndexed { i, pill -> pill.setOnClickListener { mode = modes[i].first; showMode() } }
        showMode()

        sheet.actions(
            SheetDialog.act(T.s.cancel),
            SheetDialog.Action(T.a.apply, SheetDialog.Kind.PRIMARY) {
                val intervalMs = ClickSummary.parseSeconds(etInterval.text.toString())
                if (intervalMs == null) {
                    Toast.makeText(this, T.a.intervalError, Toast.LENGTH_SHORT).show()
                    return@Action false
                }
                PreferencesHelper.setIntervalMs(this, intervalMs)
                PreferencesHelper.setRepeatMode(this, mode)
                PreferencesHelper.setRepeatCount(this, etCount.text.toString().toIntOrNull() ?: 100)
                PreferencesHelper.setRepeatDurationSec(this, (etMin.text.toString().toIntOrNull() ?: 1) * 60 + (etSec.text.toString().toIntOrNull() ?: 0))
                updateServiceState() // 첫 화면의 요약 한 줄을 새 값으로
                true
            }
        ).show()
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        startActivity(intent)
        Toast.makeText(
            this,
            T.a.findInList,
            Toast.LENGTH_LONG
        ).show()
    }

    private fun updatePermissionStates() {
        val hasAccessibility = hasAccessibilityPermission()
        if (hasAccessibility) {
            binding.badgeAccessibility.text = getString(R.string.status_granted)
            binding.badgeAccessibility.setBackgroundResource(R.drawable.bg_badge_success)
            binding.badgeAccessibility.setTextColor(ContextCompat.getColor(this, R.color.success))
            // 허용된 뒤에는 "허용됨" 배지만 남긴다(누를 수 없는 T.s.done 버튼이 같은 뜻으로 한 번 더 나오던 것)
            binding.btnGrantAccessibility.visibility = View.GONE
            binding.tvAccessibilityHint.visibility = View.GONE
            // 허용된 뒤에는 카드 대신 "화면 터치 허용됨" 한 줄만 보인다
            binding.cardAccessibility.visibility = View.GONE
            binding.rowAccessibilityOk.visibility = View.VISIBLE
        } else {
            binding.cardAccessibility.visibility = View.VISIBLE
            binding.rowAccessibilityOk.visibility = View.GONE
            binding.badgeAccessibility.text = getString(R.string.status_needed)
            binding.badgeAccessibility.setBackgroundResource(R.drawable.bg_badge_warning)
            binding.badgeAccessibility.setTextColor(ContextCompat.getColor(this, R.color.warning))
            binding.btnGrantAccessibility.visibility = View.VISIBLE
            binding.tvAccessibilityHint.visibility = View.VISIBLE
        }
        updateServiceState()
    }

    private fun updateServiceState() {
        val service = AutoClickService.instance
        val isShowing = service?.isOverlaysShowing() == true
        val isClicking = service?.isClicking == true

        if (isClicking) {
            binding.btnEmergencyStop.visibility = View.VISIBLE
            binding.btnEmergencyStop.text = T.a.emergencyStop
        } else {
            binding.btnEmergencyStop.visibility = View.GONE
        }

        if (isShowing) {
            // 이미 화면에 떠 있는 경우: 빨간색 [✕ 오토클리커 숨기기]
            binding.btnStartService.text = T.a.hideFloater
            binding.btnStartService.setBackgroundColor(ContextCompat.getColor(this, R.color.danger))
        } else {
            // 화면에 없는 경우: 파란색 [🚀 오토클리커 띄우기]
            binding.btnStartService.text = T.a.showFloater
            binding.btnStartService.setBackgroundColor(ContextCompat.getColor(this, R.color.primary))
        }
        updateStartButtonVisibility()
        // 회원 화면에는 띄우기 버튼이 없으므로, 조작판이 떠 있는지는 제목에서 알 수 있게 한다
        binding.tvGeneralModeTitle.text = T.a.generalMode + (if (isShowing) T.a.floatingNow else "")
        binding.tvClickSummary.text = ClickSummary.text(
            PreferencesHelper.getIntervalMs(this), PreferencesHelper.getRepeatMode(this),
            PreferencesHelper.getRepeatCount(this), PreferencesHelper.getRepeatDurationSec(this)
        )
        updateRallyInfoCard()
    }

    /**
     * 띄우기/숨기기 버튼은 집결을 못 쓰는 사람(일반 사용자·개발자 미리보기)에게만 보인다.
     * 회원·지휘관은 "집결 화면 열기"가 조작판까지 띄워 주므로 이 버튼을 두지 않는다(큰 버튼은 늘 하나). 조작판은 조작판의 ✕ 로 끈다.
     */
    private fun updateStartButtonVisibility() {
        binding.btnStartService.visibility = if (!PreferencesHelper.hasAccess(this)) View.VISIBLE else View.GONE
    }

    private fun roomPrefs() = hub.roomPrefs()

    private fun updateRallyInfoCard() {
        val room = roomPrefs().getString("cloud_room_number", "") ?: ""
        val admin = PreferencesHelper.isAdminMode(this)
        val hasRoom = room.isNotEmpty()
        // 방 번호를 치지 않고 서버의 방 목록에서 고른다. 방이 없으면 큰 T.a.pickRooms, 있으면 "방 바꾸기".
        binding.btnPickRoom.visibility = if (hasRoom) View.GONE else View.VISIBLE
        binding.btnChangeRoom.visibility = if (hasRoom) View.VISIBLE else View.GONE
        binding.btnShareRoom.visibility = if (admin && hasRoom) View.VISIBLE else View.GONE
        binding.btnManage.visibility = if (admin) View.VISIBLE else View.GONE
        binding.rowRoomActions.visibility = if (hasRoom || admin) View.VISIBLE else View.GONE
        // 방이 이미 있는 지휘관에게는 "방을 만들고 공유하세요" 안내를 되풀이하지 않는다
        binding.tvAuthStatusSubtitle.visibility = if (admin && hasRoom) View.GONE else View.VISIBLE
        // 방 번호는 크게, 옆에 내 역할과 군단·배정 수(마지막으로 받은 방 목록 기준이라 없으면 비운다)
        binding.rowRoomNumber.visibility = if (hasRoom) View.VISIBLE else View.GONE
        binding.tvRoomNumber.text = room
        binding.tvRoleChip.text = if (admin) T.s.commander else T.s.leader
        // 소속 표시: 정해 둔 소속, 없으면 정하라는 안내. 누르면 소속 정하기 창이 뜬다.
        binding.tvRoomGroup.text = (hub.group()?.label ?: T.a.setGroup) + if (hub.groupLocked() || hub.leaderLocked()) " 🔒" else " ›"
        binding.tvRoomSummary.text = RoomChooser.summaryFromLine(RoomListCache.load(roomPrefs()).firstOrNull { it.first == room }?.second).orEmpty()
        val status = listOf(
            when {
                hasRoom -> ""
                admin -> T.a.pickOrCreate
                else -> T.a.pickRoom
            },
            hub.rosterStatus
        ).filter { it.isNotEmpty() }.joinToString("\n")
        binding.tvRoomStatus.text = status
        binding.tvRoomStatus.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun setupRoomCard() {
        binding.btnPickRoom.setOnClickListener { hub.showRoomChooser() }
        binding.btnManage.setOnClickListener { hub.showAdminMenu() }
        binding.btnRoomHelp.setOnClickListener { hub.showRoomHelp() }
        binding.btnChangeRoom.setOnClickListener { hub.showRoomChooser() }
        binding.tvRoomGroup.setOnClickListener { hub.showGroupSheet() }
        binding.btnShareRoom.setOnClickListener { hub.shareCurrentRoom() }
    }

    private fun hasAccessibilityPermission(): Boolean {
        if (AutoClickService.isServiceRunning()) return true

        try {
            val enabledServices = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            val expectedService = "${packageName}/${AutoClickService::class.java.name}"
            val expectedShort = "${packageName}/.AutoClickService"
            val colonSplitter = enabledServices.split(":")
            for (service in colonSplitter) {
                if (service.equals(expectedService, ignoreCase = true) ||
                    service.equals(expectedShort, ignoreCase = true) ||
                    (service.contains(packageName) && service.contains("AutoClickService"))
                ) {
                    return true
                }
            }
        } catch (e: Exception) {
            // fallback
        }

        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledList = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        for (service in enabledList) {
            if (service.id.contains(packageName)) {
                return true
            }
        }
        return false
    }

    // --- 초대코드 및 지휘관 모드 관련 기능 ---

    private fun updateAuthUI() {
        val isVerified = PreferencesHelper.isVerified(this)
        val userId = PreferencesHelper.getVerifiedUserId(this)

        if (PreferencesHelper.isUserView(this)) {
            // 개발자가 일반 사용자 화면을 보는 중: 집결 기능은 가려지고 연타만 남는다
            binding.tvAuthStatusTitle.text = T.a.previewTitle
            binding.tvAuthStatusTitle.setTextColor(Color.parseColor("#F59E0B"))
            if (roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null) != null) {
                // 미리보기에서 연맹 대표를 신청해 본 상태: 일반 사용자의 대기 화면과 같게 보인다
                binding.tvAuthStatusSubtitle.text = T.a.repPendingPrefix + RallyRoles.groupLabel(roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null).orEmpty()) +
                    T.a.previewPendingTail
                binding.btnAuthAction.text = T.a.checkApproved
            } else {
                binding.tvAuthStatusSubtitle.text = T.a.previewBody
                binding.btnAuthAction.text = T.a.verify
            }
            binding.btnAuthAction.setBackgroundColor(Color.parseColor("#3B82F6"))
        } else if (PreferencesHelper.isAdminMode(this)) {
            binding.tvAuthStatusTitle.text = T.a.adminModeTitle
            binding.tvAuthStatusTitle.setTextColor(Color.parseColor("#2563EB"))
            binding.tvAuthStatusSubtitle.text = T.a.adminModeBody
            binding.btnAuthAction.text = T.a.manage
            binding.btnAuthAction.setBackgroundColor(Color.parseColor("#2563EB"))
        } else if (PreferencesHelper.isRosterAdmin(this)) {
            // 지휘관으로 등록된 기기가 집결장 화면으로 지내는 중
            binding.tvAuthStatusTitle.text = T.a.leaderModeTitle
            binding.tvAuthStatusTitle.setTextColor(Color.parseColor("#10B981"))
            binding.tvAuthStatusSubtitle.text = T.a.leaderModeBody
            binding.btnAuthAction.text = T.a.switchToCommander
        } else if (roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null) != null) {
            // 연맹 대표를 신청하고 개발자의 승인을 기다리는 중
            binding.tvAuthStatusTitle.text = T.a.repPendingTitle
            binding.tvAuthStatusTitle.setTextColor(Color.parseColor("#B45309"))
            binding.tvAuthStatusSubtitle.text = RallyRoles.groupLabel(roomPrefs().getString(AdminRosterUi.KEY_REQUEST, null).orEmpty()) +
                T.a.repPendingTail
            binding.btnAuthAction.text = T.a.checkApproved
            binding.btnAuthAction.setBackgroundColor(Color.parseColor("#475569"))
        } else if (isVerified) {
            binding.tvAuthStatusTitle.text = T.a.verifiedTitle
            binding.tvAuthStatusTitle.setTextColor(Color.parseColor("#10B981"))
            binding.tvAuthStatusSubtitle.text = if (userId.isNotEmpty()) T.a.verifiedId(userId) else T.a.verifiedBody
            binding.btnAuthAction.text = T.a.changeAuth
            binding.btnAuthAction.setBackgroundColor(Color.parseColor("#475569"))
        } else {
            binding.tvAuthStatusTitle.text = T.a.lockedTitle
            binding.tvAuthStatusTitle.setTextColor(Color.parseColor("#F59E0B"))
            binding.tvAuthStatusSubtitle.text = T.a.lockedBody
            binding.btnAuthAction.text = T.a.verify
            binding.btnAuthAction.setBackgroundColor(Color.parseColor("#3B82F6"))
        }
        // 전환 버튼은 서버 명단에 있다고 확인된 기기에만 보이고, 그때는 열쇠(코드 입력) 아이콘이 필요 없다
        val userView = PreferencesHelper.isUserView(this)
        val roster = PreferencesHelper.isRosterAdmin(this) && !userView
        // 화면 전환 막대: 역할이 여럿인 기기에만 보이고, 지금 화면인 칸이 밝게 표시된다("일반 화면" 칸은 개발자에게만)
        val adminMode = PreferencesHelper.isAdminMode(this)
        val seg = RoleSwitch.model(roomPrefs().getBoolean("is_owner_cached", false), PreferencesHelper.isRosterAdmin(this), userView, adminMode)
        binding.roleSegments.visibility = if (seg.visible) View.VISIBLE else View.GONE
        binding.segUser.visibility = if (seg.showUser) View.VISIBLE else View.GONE
        listOf(binding.segUser to RoleSwitch.Seg.USER, binding.segLeader to RoleSwitch.Seg.LEADER, binding.segAdmin to RoleSwitch.Seg.ADMIN).forEach { (v, s) ->
            val on = s == seg.selected
            if (on) v.setBackgroundResource(R.drawable.bg_segment_on) else v.background = null
            v.setTextColor(ContextCompat.getColor(this, if (on) R.color.text_primary else R.color.text_secondary))
            v.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        // 지휘관 화면과 (명단에 있는) 집결장 화면에서는 상태 카드를 두지 않는다: 전환은 위 막대, 관리는 집결 방 카드의 T.a.manage
        binding.cardAuthStatus.visibility = if (!userView && (adminMode || roster)) View.GONE else View.VISIBLE
        binding.btnAdminIcon.visibility = if (roster) View.GONE else View.VISIBLE // 미리보기에서는 일반 사용자처럼 보인다
        // 집결장 화면에서는 위쪽 전환 버튼 하나만 둔다: 카드 안에 같은 T.a.switchToCommander을 또 두지 않는다
        // 일반 화면 미리보기에서는 일반 사용자와 같은 버튼(인증하기)이 보인다. 돌아가는 것은 위쪽 막대의 집결장·지휘관 칸이다.
        binding.btnAuthAction.visibility =
            if (!userView && roster && !PreferencesHelper.isAdminMode(this)) View.GONE else View.VISIBLE
        // 집결 방 카드는 인증한 회원·지휘관에게만 보인다
        binding.cardRallyRoom.visibility = if (PreferencesHelper.hasAccess(this)) View.VISIBLE else View.GONE
        binding.bottomBar.visibility = binding.cardRallyRoom.visibility // "집결 화면 열기"는 화면 맨 아래에 고정
        updateStartButtonVisibility()
        // 조작판이 떠 있는 채로 인증 상태가 바뀌어도 집결·헌터 아이콘이 바로 맞춰지게 한다
        AutoClickService.instance?.refreshMemberIcons()
    }

    companion object {
        const val EXTRA_OPEN_HIDDEN_OBJ = "open_hidden_obj_settings"
    }
}
