package com.sejun.autoclicker

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.TextView
import android.widget.Toast

/**
 * 집결 방·인증·지휘관 관리·역할 전환 등 앱의 핵심 흐름.
 * [HomeActivity]와 게임 위 설정 팝업([AutoClickService]) 양쪽에서 똑같이 쓰기 위해 [Context] 기반으로 분리했다.
 */
internal class RallyHub(
    private val context: Context,
    private val onStateChanged: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    var rosterStatus: String = ""
        private set

    private fun ui(block: () -> Unit) {
        mainHandler.post {
            if (context is Activity && (context.isFinishing || context.isDestroyed)) return@post
            block()
        }
    }

    private fun toast(msg: String, length: Int = Toast.LENGTH_SHORT) {
        Toast.makeText(context, msg, length).show()
    }

    fun roomPrefs() = context.getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)

    private fun roomAuth() = FirebaseAuthClient(
        BuildConfig.FIREBASE_API_KEY,
        load = { roomPrefs().getString("fb_refresh", null) },
        save = { t -> roomPrefs().edit().putString("fb_refresh", t).apply() }
    )

    fun adminServer() = AdminServer(RallyRoomSync.DB_URL, roomAuth())

    fun group(): RallyGroup? = RallyGroup.load(roomPrefs())

    private fun roomKey(code: String): String = RallyGroup.keyFor(group(), code)

    fun leaderLocked(): Boolean =
        roomPrefs().getBoolean("leader_group_locked", false) && !PreferencesHelper.isRosterAdmin(context) &&
            !roomPrefs().getBoolean("is_owner_cached", false)

    fun groupLocked(): Boolean =
        roomPrefs().getBoolean("group_locked", false) && PreferencesHelper.isRosterAdmin(context) &&
            !roomPrefs().getBoolean("is_owner_cached", false)

    private fun rememberOwner(owner: Check) {
        if (owner == Check.UNKNOWN) return
        roomPrefs().edit().putBoolean("is_owner_cached", owner == Check.YES).apply()
    }

    private fun clipboardText(): String = try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun applyGroup(next: RallyGroup, notice: String) {
        RallyGroup.save(roomPrefs(), next)
        roomPrefs().edit().remove("cloud_room_number").remove("cloud_room_creatable").apply()
        RallyRoomHistory.load(roomPrefs()).forEach { RallyRoomHistory.forget(roomPrefs(), it) }
        RoomListCache.save(roomPrefs(), emptyList())
        AutoClickService.instance?.leaveRallyRoom()
        rosterStatus = ""
        toast(notice, Toast.LENGTH_LONG)
    }

    private fun syncServerGroup(server: AdminServer, uid: String, owner: Boolean) {
        val me = server.myAdmin(uid)
        if (me.error != null) return
        val entry = me.value
        val serverGroup = RallyGroup.fromId(entry?.group)
        val locked = serverGroup != null && !owner
        roomPrefs().edit().putBoolean("group_locked", locked).putBoolean("is_rep_cached", entry?.rep == true).apply()
        ui {
            if (locked && serverGroup != null && serverGroup != group()) {
                applyGroup(serverGroup, T.a.groupAssigned(serverGroup.label))
            }
            onStateChanged()
        }
    }

    fun verifyServerAdmin() {
        if (!PreferencesHelper.isAdminMode(context)) return
        val viaServer = PreferencesHelper.isAdminViaServer(context)
        Thread {
            val server = adminServer()
            val uid = server.uid().value ?: return@Thread
            val owner = server.isOwner(uid)
            rememberOwner(owner)
            val admin = if (owner == Check.YES) Check.YES else server.isAdmin(uid)
            val inRoster = if (owner == Check.YES) server.isAdmin(uid) else admin
            if (inRoster == Check.YES) server.reportSelf(uid, System.currentTimeMillis(), BuildConfig.VERSION_NAME)
            if (owner != Check.UNKNOWN && admin == Check.YES) syncServerGroup(server, uid, owner == Check.YES)
            AdminRoster.rosterEntry(owner, admin).let { known ->
                if (known != Check.UNKNOWN && PreferencesHelper.isRosterAdmin(context) != (known == Check.YES)) {
                    PreferencesHelper.setRosterAdmin(context, known == Check.YES)
                    ui { onStateChanged() }
                }
            }
            when (AdminRoster.reconcile(viaServer, owner, admin)) {
                AdminModeFix.KEEP -> Unit
                AdminModeFix.MARK_SERVER -> PreferencesHelper.setAdminViaServer(context, true)
                AdminModeFix.CLEAR -> ui {
                    roomPrefs().edit().putBoolean("group_locked", false).putBoolean("is_rep_cached", false).apply()
                    PreferencesHelper.setAdminMode(context, false)
                    PreferencesHelper.setAdminViaServer(context, false)
                    AutoClickService.instance?.leaveRallyRoom()
                    toast(T.a.demoted, Toast.LENGTH_LONG)
                    onStateChanged()
                }
            }
        }.start()
    }

    fun showRoomHelp() {
        SheetDialog(context, T.a.roomHelpTitle, T.a.roomHelpBody)
            .actions(SheetDialog.act(T.s.ok, SheetDialog.Kind.PRIMARY)).show()
    }

    fun shareCurrentRoom() {
        val code = roomPrefs().getString("cloud_room_number", "") ?: ""
        if (code.isEmpty()) {
            toast(T.a.createFirst)
            return
        }
        val groupLine = group()?.let { it.shareLine + "\n" }.orEmpty()
        TextShare.sheet(context, T.x.roomShareTitle, T.x.roomNumber, T.x.roomShare(groupLine, code))
    }

    fun showGroupSheet(then: () -> Unit = {}) {
        if (groupLocked()) {
            toast(T.a.groupByOthers, Toast.LENGTH_LONG)
            return
        }
        if (leaderLocked()) {
            toast(T.a.groupByCode, Toast.LENGTH_LONG)
            showVerificationDialog()
            return
        }
        val current = group()
        val copied = if (current == null) InviteText.groupIn(clipboardText()) else null
        val shown = current ?: copied
        val sheet = SheetDialog(
            context, T.a.setGroup,
            (if (copied != null) T.a.groupFromCopied else "") + T.a.groupBody
        )
        val server = sheet.field(T.a.serverHint, RallyGroup.MAX_SERVER, InputType.TYPE_CLASS_NUMBER, shown?.server.orEmpty())
        val alliance = sheet.field(
            T.a.allianceHint, RallyGroup.MAX_ALLIANCE,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            shown?.alliance.orEmpty(), top = 10
        )
        sheet.actions(
            SheetDialog.act(T.s.cancel),
            SheetDialog.Action(T.a.save, SheetDialog.Kind.PRIMARY) {
                val problem = RallyGroup.problem(server.text?.toString(), alliance.text?.toString())
                val next = RallyGroup.of(server.text?.toString(), alliance.text?.toString())
                if (problem != null || next == null) {
                    toast(problem ?: T.a.groupCheck)
                    false
                } else {
                    if (next != current) applyGroup(next, T.a.groupSet(next.label))
                    onStateChanged()
                    then()
                    true
                }
            }
        ).show()
    }

    fun openRepRequest() {
        AdminRosterUi(context, adminServer()).showRepRequest(
            onApproved = { enterFromRoster(askCodeIfNot = false) },
            onChanged = { onStateChanged() },
            preview = PreferencesHelper.isUserView(context)
        )
    }

    fun showRoomChooser() {
        if (group() == null) { showGroupSheet { showRoomChooser() }; return }
        val current = roomPrefs().getString("cloud_room_number", "") ?: ""
        val admin = PreferencesHelper.isAdminMode(context)
        toast(T.a.loadingRooms)
        Thread {
            val r = AdminServer(RallyRoomSync.DB_URL, roomAuth()).loadRoomsOnly(group())
            val overviews = if (r.error != null) null else RoomList.summarize(r.value, null)
            val server = overviews?.map { it.code to RoomList.lineBrief(it) }
            ui {
                if (!server.isNullOrEmpty()) RoomListCache.save(roomPrefs(), server)
                val entries = RoomChooser.entries(server, RallyRoomHistory.load(roomPrefs()), current, admin)
                val badges = overviews.orEmpty().associate { it.code to RoomChooser.badge(it.assigned, it.teamCount) }
                RoomSheet(
                    context,
                    rows = entries.filter { it.kind == RoomChooser.Kind.ROOM }.map { RoomSheet.Row(it.code, badges[it.code], it.deletable) },
                    current = current,
                    note = RoomChooser.note(server, r.error),
                    showNew = entries.any { it.kind == RoomChooser.Kind.NEW },
                    showType = entries.any { it.kind == RoomChooser.Kind.TYPE },
                    onPick = { code ->
                        if (code == current) toast(T.a.alreadyHere)
                        else joinRoom(code)
                    },
                    onNew = { askNewRoom() },
                    onType = { askRoomNumber() },
                    onDelete = { code, done -> deleteRoom(code, done) }
                ).show()
            }
        }.start()
    }

    private fun deleteRoom(code: String, done: (Boolean) -> Unit) {
        Thread {
            val err = adminServer().deleteRoom(roomKey(code))
            ui {
                if (err != null) { toast(T.a.deleteFailed(err), Toast.LENGTH_LONG); done(false); return@ui }
                RallyRoomHistory.forget(roomPrefs(), code)
                RoomListCache.save(roomPrefs(), RoomListCache.load(roomPrefs()).filter { it.first != code })
                if (code == (roomPrefs().getString("cloud_room_number", "") ?: "")) {
                    roomPrefs().edit().remove("cloud_room_number").remove("cloud_room_creatable").apply()
                    AutoClickService.instance?.leaveRallyRoom()
                    rosterStatus = ""
                }
                toast(T.a.roomDeleted(code))
                onStateChanged()
                done(true)
            }
        }.start()
    }

    private fun askRoomNumber() {
        InputSheet(
            context,
            title = T.a.enterCodeTitle,
            message = T.a.enterCodeBody,
            fields = listOf(InputSheet.Field(hint = T.a.codeHint, maxLength = 8)),
            submitLabel = T.a.enter
        ) { v ->
            val code = v[0].trim()
            if (code.length < 4) { toast(T.a.codeTooShort); false }
            else { joinRoom(code); true }
        }.show()
    }

    private fun askCharName(onDone: (String) -> Unit) {
        InputSheet(
            context,
            title = T.a.nameTitle,
            message = T.a.nameBody,
            fields = listOf(InputSheet.Field(hint = T.a.nameHint, maxLength = 20, inputType = InputType.TYPE_CLASS_TEXT)),
            submitLabel = T.s.ok
        ) { v ->
            val name = RallyRoster.cleanName(v[0])
            if (name.isEmpty()) { toast(T.a.nameRequired); false }
            else { PreferencesHelper.setRallyCharacterName(context, name); onDone(name); true }
        }.show()
    }

    private fun joinRoom(code: String) {
        val admin = PreferencesHelper.isAdminMode(context)
        val name = RallyRoster.cleanName(PreferencesHelper.getRallyCharacterName(context))
        if (!admin && name.isEmpty()) { askCharName { joinRoom(code) }; return }

        fun enter() {
            roomPrefs().edit().putString("cloud_room_number", code).putString("cloud_room_creatable", code).apply()
            RallyRoomHistory.record(roomPrefs(), code)
            AutoClickService.instance?.leaveRallyRoom()
            toast(T.a.joined(code))
            if (admin) {
                rosterStatus = ""
            } else {
                rosterStatus = T.a.registering
                val memberId = PreferencesHelper.getRallyMemberId(context)
                Thread {
                    val err = RallyRoomSync.registerMember(RallyRoomSync.DB_URL, roomAuth(), roomKey(code), memberId, name)
                    ui {
                        rosterStatus = if (err == null) T.a.registered(name) else T.a.registerFailed(err)
                        onStateChanged()
                    }
                }.start()
            }
            onStateChanged()
        }
        fun fail(status: String, toastMsg: String) {
            rosterStatus = "✗ $status"
            toast(toastMsg, Toast.LENGTH_LONG)
            onStateChanged()
        }
        rosterStatus = T.a.checkingRoom
        onStateChanged()
        if (admin) {
            Thread {
                val codes = RallyRoomSync.roomCodes(RallyRoomSync.DB_URL, roomAuth(), group())
                ui {
                    when (RoomLimit.decide(codes, code)) {
                        RoomLimit.Verdict.ALLOW -> enter()
                        RoomLimit.Verdict.FULL -> fail(RoomLimit.fullMessage(), RoomLimit.fullMessage())
                        RoomLimit.Verdict.UNKNOWN -> fail(T.a.roomCheckFailedStatus, T.a.roomCheckFailed)
                    }
                }
            }.start()
        } else {
            Thread {
                val exists = RallyRoomSync.roomExists(RallyRoomSync.DB_URL, roomAuth(), roomKey(code))
                ui {
                    when (exists) {
                        true -> enter()
                        false -> fail(T.a.noSuchRoomStatus(group()?.label ?: T.s.none), T.a.noSuchRoom)
                        null -> fail(T.a.roomCheckFailedStatus, T.a.roomCheckFailed)
                    }
                }
            }.start()
        }
    }

    private fun askNewRoom() {
        val current = roomPrefs().getString("cloud_room_number", "") ?: ""
        val moving = if (current.isEmpty()) "" else T.a.movingNote(current)
        InputSheet(
            context,
            title = T.a.newRoomTitle,
            message = T.a.newRoomBody(moving),
            fields = listOf(InputSheet.Field(hint = T.a.newRoomHint, maxLength = 8)),
            submitLabel = T.a.create
        ) { v -> createNewRoom(v[0]); true }.show()
    }

    private fun createNewRoom(typed: String) {
        Thread {
            val codes = RallyRoomSync.roomCodes(RallyRoomSync.DB_URL, roomAuth(), group())
            var code = ""
            val problem: String? = when {
                codes == null -> T.a.roomCheckFailed
                else -> when (RoomChooser.newRoom(typed, codes)) {
                    RoomChooser.NewRoom.TOO_SHORT -> T.a.codeTooShort
                    RoomChooser.NewRoom.EXISTS -> T.a.roomExists
                    else -> {
                        code = typed.trim().ifEmpty { generateSequence { (100000..999999).random().toString() }.first { it !in codes } }
                        if (RoomLimit.decide(codes, code) == RoomLimit.Verdict.FULL) RoomLimit.fullMessage()
                        else RallyRoomSync.createRoom(RallyRoomSync.DB_URL, roomAuth(), roomKey(code))?.let { T.a.createFailed(it) }
                    }
                }
            }
            ui {
                if (problem != null) { toast(problem, Toast.LENGTH_LONG); return@ui }
                roomPrefs().edit().putString("cloud_room_number", code).putString("cloud_room_creatable", code).apply()
                RallyRoomHistory.record(roomPrefs(), code)
                AutoClickService.instance?.leaveRallyRoom()
                rosterStatus = ""
                toast(T.a.roomCreated(code), Toast.LENGTH_LONG)
                onStateChanged()
            }
        }.start()
    }

    fun showAdminMenu() {
        val owner = roomPrefs().getBoolean("is_owner_cached", false)
        val items = buildList {
            add(MenuSheet.Item(T.a.menuIssueCode) { showAdminPanelDialog() })
            if (owner) add(MenuSheet.Item(T.a.menuAdmin, T.a.devOnly) { AdminRosterUi(context, adminServer()).showManage() })
            if (owner) add(MenuSheet.Item(T.a.menuMyId) { AdminRosterUi(context, adminServer()).showMyId() })
            if (!owner && roomPrefs().getBoolean("is_rep_cached", false)) {
                add(MenuSheet.Item(T.a.menuAlliance, T.a.repOnly) { AdminRosterUi(context, adminServer()).showMyAlliance() })
            }
            if (!PreferencesHelper.isRosterAdmin(context)) add(MenuSheet.Item(T.a.menuToLeader) { switchToLeader() })
            add(MenuSheet.Item(T.a.manual) { ManualActivity.open(context) })
        }
        MenuSheet(context, T.s.commander, items).show()
    }

    fun showVerificationDialog() {
        val invite = InviteText.parse(clipboardText())
        val knownGroup = invite?.group ?: group()
        InputSheet(
            context,
            title = T.a.verifyTitle,
            message = if (invite != null) T.a.verifyFilled else T.a.verifyBody,
            fields = listOf(
                InputSheet.Field(
                    hint = T.a.hintEmail, maxLength = 100, label = T.a.labelEmail,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                    initial = invite?.id ?: PreferencesHelper.getVerifiedUserId(context)
                ),
                InputSheet.Field(
                    hint = T.a.hintCode, maxLength = 20, label = T.a.labelCode,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS,
                    initial = invite?.code.orEmpty()
                ),
                InputSheet.Field(
                    hint = T.a.hintServer, maxLength = RallyGroup.MAX_SERVER, label = T.a.labelServer,
                    inputType = InputType.TYPE_CLASS_NUMBER, initial = knownGroup?.server.orEmpty()
                ),
                InputSheet.Field(
                    hint = T.a.hintAlliance, maxLength = RallyGroup.MAX_ALLIANCE, label = T.a.labelAlliance,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    initial = knownGroup?.alliance.orEmpty()
                )
            ),
            submitLabel = T.a.verifySubmit,
            showCancel = false,
            link = InputSheet.Link(T.a.linkAdminLogin) { showAdminLoginDialog() }
        ) { v ->
            val userId = v[0].trim()
            val code = v[1].trim()
            if (userId.isEmpty()) {
                toast(T.a.needEmail); false
            } else if (code.isEmpty()) {
                toast(T.a.needCode); false
            } else if (RallyGroup.problem(v[2], v[3]) != null) {
                toast(RallyGroup.problem(v[2], v[3]).orEmpty()); false
            } else {
                val codeGroup = RallyGroup.of(v[2], v[3])
                if (codeGroup != null && InvitationManager.verifyInviteCode(context, userId, code, codeGroup)) {
                    PreferencesHelper.setVerified(context, true, userId)
                    roomPrefs().edit().putBoolean("leader_group_locked", true).apply()
                    if (codeGroup != group() && !groupLocked()) {
                        applyGroup(codeGroup, T.a.verifiedGroup(codeGroup.label))
                    } else {
                        toast(T.a.verifiedWelcome, Toast.LENGTH_LONG)
                    }
                    onStateChanged()
                    true
                } else if (InvitationManager.isOldInviteCode(userId, code)) {
                    toast(T.a.oldCode, Toast.LENGTH_LONG); false
                } else {
                    toast(T.a.codeMismatch, Toast.LENGTH_LONG); false
                }
            }
        }.show()
    }

    fun showAdminLoginDialog() {
        val owner = roomPrefs().getBoolean("is_owner_cached", false)
        val intro = if (owner) T.a.loginIntroOwner else T.a.loginIntro
        InputSheet(
            context,
            title = T.a.loginTitle,
            message = intro + T.a.loginTail,
            fields = listOf(InputSheet.Field(
                hint = T.a.loginHint, maxLength = 40,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            )),
            submitLabel = T.s.ok,
            link = InputSheet.Link(T.a.linkMyId) { AdminRosterUi(context, adminServer()).showMyId() },
            extra = InputSheet.Link(T.a.linkRepRequest) { openRepRequest() }
        ) { v ->
            val typed = v[0].trim()
            if (typed.isEmpty()) {
                enterFromRoster(askCodeIfNot = false)
            } else if (AdminRoster.looksLikeCode(typed)) {
                toast(T.a.checkingCode)
                Thread {
                    val server = adminServer()
                    val err = server.redeem(typed)
                    if (err == null) server.uid().value?.let { syncServerGroup(server, it, owner = false) }
                    ui {
                        if (err == null) {
                            PreferencesHelper.setAdminMode(context, true)
                            PreferencesHelper.setAdminViaServer(context, true)
                            PreferencesHelper.setRosterAdmin(context, true)
                            AutoClickService.instance?.leaveRallyRoom()
                            onStateChanged()
                            toast(T.a.commanderRegistered, Toast.LENGTH_LONG)
                        } else {
                            toast("$err", Toast.LENGTH_LONG)
                        }
                    }
                }.start()
            } else {
                toast(T.a.codePrefixError, Toast.LENGTH_LONG)
            }
            true
        }.show()
    }

    fun enterUserView() {
        toast(T.a.checkingOwner)
        Thread {
            val server = adminServer()
            val uid = server.uid().value
            val owner = if (uid == null) Check.UNKNOWN else server.isOwner(uid)
            rememberOwner(owner)
            ui {
                when (owner) {
                    Check.YES -> setUserView(true)
                    Check.NO -> {
                        toast(T.a.ownerOnly, Toast.LENGTH_LONG)
                        onStateChanged()
                    }
                    Check.UNKNOWN -> toast(T.a.serverCheckFailedNet, Toast.LENGTH_LONG)
                }
            }
        }.start()
    }

    fun setUserView(on: Boolean) {
        PreferencesHelper.setUserView(context, on)
        AutoClickService.instance?.leaveRallyRoom()
        toast(if (on) T.a.toUserView else T.a.toDevView)
        onStateChanged()
    }

    fun switchToLeader() {
        PreferencesHelper.setAdminMode(context, false)
        PreferencesHelper.setAdminViaServer(context, false)
        AutoClickService.instance?.leaveRallyRoom()
        toast(T.a.toLeader)
        onStateChanged()
    }

    fun enterFromRoster(askCodeIfNot: Boolean) {
        toast(T.a.checkingRoster)
        Thread {
            val server = adminServer()
            val uid = server.uid().value
            val owner = if (uid == null) Check.UNKNOWN else server.isOwner(uid)
            rememberOwner(owner)
            val admin = if (uid == null) Check.UNKNOWN else if (owner == Check.YES) Check.YES else server.isAdmin(uid)
            if (uid != null && owner != Check.UNKNOWN && admin == Check.YES) syncServerGroup(server, uid, owner == Check.YES)
            ui {
                when (AdminRoster.rosterEntry(owner, admin)) {
                    Check.YES -> {
                        roomPrefs().edit().remove(AdminRosterUi.KEY_REQUEST).apply()
                        if (PreferencesHelper.isUserView(context)) PreferencesHelper.setUserView(context, false)
                        PreferencesHelper.setAdminMode(context, true)
                        PreferencesHelper.setAdminViaServer(context, true)
                        PreferencesHelper.setRosterAdmin(context, true)
                        AutoClickService.instance?.leaveRallyRoom()
                        onStateChanged()
                        toast(if (owner == Check.YES) T.a.enteredOwner else T.a.toCommander)
                    }
                    Check.NO -> {
                        PreferencesHelper.setRosterAdmin(context, false)
                        onStateChanged()
                        toast(T.a.notOnRoster, Toast.LENGTH_LONG)
                        if (askCodeIfNot) showAdminLoginDialog()
                    }
                    Check.UNKNOWN -> toast(T.a.serverCheckFailed, Toast.LENGTH_LONG)
                }
            }
        }.start()
    }

    fun showAdminPanelDialog() {
        val sheet = SheetDialog(context, T.a.menuIssueCode, T.a.issueBody)
        val etTargetId = sheet.field(
            hint = T.a.issueHint, maxLength = 100,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        )

        val shareTitle = T.x.leaderCodeTitle
        var shareMsg = ""
        val afterMade = mutableListOf<View>()

        val btnGenerate = sheet.wideButton(T.a.makeCode, SheetDialog.Kind.OUTLINE, top = 12) { }

        val resultCard = sheet.card(top = 14)
        val tvCode = sheet.line(resultCard, "", bold = true).apply {
            textSize = 22f; setTextColor(SheetDialog.BLUE); gravity = Gravity.CENTER
            setTextIsSelectable(true)
        }
        val tvPreview = sheet.line(resultCard, "", small = true, top = 8)
        afterMade += resultCard
        afterMade += sheet.wideButton(T.a.sendKakao, top = 14) { TextShare.toKakao(context, shareTitle, shareMsg) }
        afterMade += sheet.equalRow(
            sheet.pill(T.a.copy) { TextShare.copy(context, shareTitle, shareMsg) },
            sheet.pill(T.a.sendOther) { TextShare.chooser(context, shareTitle, shareMsg) }
        )
        afterMade.forEach { it.visibility = View.GONE }

        btnGenerate.setOnClickListener {
            val memberId = etTargetId.text.toString().trim()
            if (memberId.isEmpty()) {
                toast(T.a.needEmail)
                return@setOnClickListener
            }
            val codeGroup = group()
            if (codeGroup == null) {
                toast(T.a.needGroupForCode, Toast.LENGTH_LONG)
                return@setOnClickListener
            }
            val code = InvitationManager.generateInviteCode(memberId, codeGroup)
            if (code.isEmpty()) {
                toast(T.a.noCodeSecret, Toast.LENGTH_LONG)
                return@setOnClickListener
            }
            val room = roomPrefs().getString("cloud_room_number", "") ?: ""
            val roomLine = "\n" + codeGroup.shareLine + if (room.isEmpty()) "" else T.x.inviteRoomLine(room)
            shareMsg = T.x.leaderInvite(memberId, code, roomLine)
            tvCode.text = code
            tvPreview.text = shareMsg
            afterMade.forEach { it.visibility = View.VISIBLE }
            toast(T.a.codeMade)
        }

        sheet.actions(SheetDialog.act(T.s.close)).show()
    }

    fun showHiddenObjectSettingsDialog() {
        val prefs = roomPrefs()
        val currentKey = prefs.getString("hidden_object_api_key", "") ?: ""
        var selectedModel = prefs.getString("hidden_object_model", HiddenObjectFinder.MODEL_FLASH)
            ?: HiddenObjectFinder.MODEL_FLASH

        val sheet = SheetDialog(context, T.x.hiddenObjKeyTitle, T.x.hiddenObjModelLabel)
        val etKey = sheet.field(
            hint = T.x.hiddenObjKeyHint,
            maxLength = 500,
            initial = currentKey,
        )
        sheet.wideButton(T.x.hiddenObjPaste, SheetDialog.Kind.OUTLINE, top = 8) {
            val text = clipboardText().trim()
            if (text.isNotEmpty()) {
                etKey.setText(text)
                etKey.setSelection(text.length)
            }
        }

        lateinit var btnFlash: TextView
        lateinit var btnLite: TextView
        lateinit var btnPro: TextView
        fun refreshModelButtons() {
            btnFlash.text = (if (selectedModel == HiddenObjectFinder.MODEL_FLASH) "✓ " else "") + T.x.hiddenObjModelFlash
            btnLite.text = (if (selectedModel == HiddenObjectFinder.MODEL_LITE) "✓ " else "") + T.x.hiddenObjModelLite
            btnPro.text = (if (selectedModel == HiddenObjectFinder.MODEL_PRO) "✓ " else "") + T.x.hiddenObjModelPro
        }
        btnFlash = sheet.wideButton(T.x.hiddenObjModelFlash, SheetDialog.Kind.OUTLINE, top = 12) {
            selectedModel = HiddenObjectFinder.MODEL_FLASH
            refreshModelButtons()
        }
        btnLite = sheet.wideButton(T.x.hiddenObjModelLite, SheetDialog.Kind.OUTLINE, top = 8) {
            selectedModel = HiddenObjectFinder.MODEL_LITE
            refreshModelButtons()
        }
        btnPro = sheet.wideButton(T.x.hiddenObjModelPro, SheetDialog.Kind.OUTLINE, top = 8) {
            selectedModel = HiddenObjectFinder.MODEL_PRO
            refreshModelButtons()
        }
        refreshModelButtons()

        sheet.actions(
            SheetDialog.act(T.s.cancel),
            SheetDialog.act(T.a.save, SheetDialog.Kind.PRIMARY) {
                prefs.edit()
                    .putString("hidden_object_api_key", etKey.text.toString().trim())
                    .putString("hidden_object_model", selectedModel)
                    .apply()
                toast(T.x.hiddenObjKeySaved)
            }
        ).show()
    }
}
