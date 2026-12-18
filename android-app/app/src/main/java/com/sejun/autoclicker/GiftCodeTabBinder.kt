package com.sejun.autoclicker

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 게임 위 설정 팝업의 3번째 탭("🎁 쿠폰") 화면을 채우고 동작을 연결한다.
 * - 현재 활성 기프트 코드 미리보기(wosrewards.com에서 자동 확인)
 * - 플레이어 ID 목록 저장/추가/삭제/여러 줄 붙여넣기
 * - "쿠폰 받으러 가기" → 어두운 전체 화면 [GiftCodeActivity] 실행
 */
internal class GiftCodeTabBinder(
    private val context: Context,
    private val container: LinearLayout,
    private val defaultServerProvider: () -> String,
    private val vibrate: (Long) -> Unit,
    private val toast: (String) -> Unit,
    private val onOpenWeb: () -> Unit,
) {
    private val dp: Float get() = context.resources.displayMetrics.density
    private fun px(v: Int): Int = (v * dp).toInt()
    private fun prefs() = context.getSharedPreferences("AutoClickerPrefs", Context.MODE_PRIVATE)

    private var accounts: List<GiftCodeAccount> = emptyList()
    private var bulkMode: Boolean = false
    private var activeCodesFetched: Boolean = false
    private var activeCodes: List<String> = emptyList()

    lateinit var listScrollView: MaxHeightScrollView
        private set

    private lateinit var tvActiveTitle: TextView
    private lateinit var tvActiveCodes: TextView
    private lateinit var tvCount: TextView
    private lateinit var btnSubSingle: TextView
    private lateinit var btnSubBulk: TextView
    private lateinit var singlePanel: LinearLayout
    private lateinit var bulkPanel: LinearLayout
    private lateinit var etId: EditText
    private lateinit var etServer: EditText
    private lateinit var etName: EditText
    private lateinit var tvSingleErr: TextView
    private lateinit var listRows: LinearLayout
    private lateinit var etBulk: EditText
    private lateinit var tvBulkErr: TextView
    private lateinit var btnOpenWeb: TextView

    private fun box(bgHex: String, radiusDp: Int, strokeHex: String? = null) = GradientDrawable().apply {
        setColor(Color.parseColor(bgHex))
        cornerRadius = radiusDp * dp
        if (strokeHex != null) setStroke(Math.max(1, (1f * dp).toInt()), Color.parseColor(strokeHex))
    }

    private fun label(text: String, sp: Float, hex: String, bold: Boolean = false) = TextView(context).apply {
        this.text = text
        textSize = sp
        setTextColor(Color.parseColor(hex))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = px(top) }

    fun bind() {
        container.removeAllViews()
        accounts = GiftCodeAccounts.decode(prefs().getString(GiftCodeAccounts.PREF_KEY, null))

        // 1. 활성 기프트 코드 미리보기 상자
        val activeBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = box("#172135", 10, "#26344D")
            setPadding(px(10), px(8), px(10), px(8))
            setOnClickListener { hideKeyboard() }
        }
        tvActiveTitle = label("● " + T.a.giftActiveLoading, 11.5f, "#34D399", bold = true)
        tvActiveCodes = label("", 12f, "#E2E8F0", bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        activeBox.addView(tvActiveTitle, lp())
        activeBox.addView(tvActiveCodes, lp(top = 3))
        container.addView(activeBox, lp())

        // 2. 제목 줄: 플레이어 ID 목록 | N / 50명
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { hideKeyboard() }
        }
        header.addView(label(T.a.giftIdListTitle, 12.5f, "#CBD5E1", bold = true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tvCount = label("", 12f, "#38BDF8", bold = true)
        header.addView(tvCount, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(header, lp(top = 10))

        // 3. 입력 방식 전환(하나씩 추가 | 여러 줄 붙여넣기)
        val subBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = box("#172135", 10, "#26344D")
            setPadding(px(3), px(3), px(3), px(3))
        }
        btnSubSingle = label(T.a.giftTabSingle, 11.5f, "#FFFFFF", bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { vibrate(15); setBulkMode(false) }
        }
        btnSubBulk = label(T.a.giftTabBulk, 11.5f, "#94A3B8", bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { vibrate(15); setBulkMode(true) }
        }
        subBar.addView(btnSubSingle, LinearLayout.LayoutParams(0, px(28), 1f))
        subBar.addView(btnSubBulk, LinearLayout.LayoutParams(0, px(28), 1f).apply { marginStart = px(3) })
        container.addView(subBar, lp(top = 6))

        // 4-A. 하나씩 추가 영역 + 저장된 ID 스크롤 목록
        singlePanel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val inputCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = box("#172135", 10, "#26344D")
            setPadding(px(8), px(8), px(8), px(8))
        }
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        etId = darkInput(T.a.giftIdHint, InputType.TYPE_CLASS_NUMBER, 10)
        etServer = darkInput(T.a.giftServerHint, InputType.TYPE_CLASS_NUMBER, 5).apply {
            val def = preferredServer()
            if (def.isNotEmpty()) setText(def)
        }
        row1.addView(etId, LinearLayout.LayoutParams(0, px(34), 6.5f))
        row1.addView(etServer, LinearLayout.LayoutParams(0, px(34), 3.5f).apply { marginStart = px(6) })
        inputCard.addView(row1, lp())

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        etName = darkInput(T.a.giftNameHint, InputType.TYPE_CLASS_TEXT, GiftCodeAccounts.MAX_NAME)
        val btnAdd = label(T.a.giftAddBtn, 12f, "#FFFFFF", bold = true).apply {
            gravity = Gravity.CENTER
            background = box("#2563EB", 8)
            setPadding(px(12), 0, px(12), 0)
            setOnClickListener { onAddSingle() }
        }
        row2.addView(etName, LinearLayout.LayoutParams(0, px(34), 1f))
        row2.addView(btnAdd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(34)).apply { marginStart = px(6) })
        inputCard.addView(row2, lp(top = 6))

        // 클립보드에서 '플레이어ID 서버 이름'(1줄 또는 여러 줄)을 원터치로 일괄 추가
        val btnQuickPaste = label(T.a.giftQuickPasteBtn, 11.5f, "#38BDF8", bold = true).apply {
            gravity = Gravity.CENTER
            background = box("#0B1220", 8, "#334155")
            setOnClickListener { onQuickPaste() }
        }
        inputCard.addView(btnQuickPaste, lp(ViewGroup.LayoutParams.MATCH_PARENT, px(32), top = 6))

        tvSingleErr = label("", 11.5f, "#F87171").apply { visibility = View.GONE }
        inputCard.addView(tvSingleErr, lp(top = 5))
        singlePanel.addView(inputCard, lp(top = 8))

        listRows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        listScrollView = MaxHeightScrollView(context).apply {
            maxHeightPx = px(148)
            isVerticalScrollBarEnabled = true
            addView(listRows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        singlePanel.addView(listScrollView, lp(top = 8))
        container.addView(singlePanel, lp())

        // 4-B. 여러 줄 붙여넣기 영역
        bulkPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        bulkPanel.addView(label(T.a.giftBulkGuide, 11.5f, "#94A3B8").apply {
            setOnClickListener { hideKeyboard() }
        }, lp(top = 8))
        etBulk = EditText(context).apply {
            background = box("#0B1220", 10, "#334155")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            hint = "184290312 2000 Main"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
            movementMethod = ScrollingMovementMethod.getInstance()
            setPadding(px(10), px(8), px(10), px(8))
            setOnTouchListener { v, event ->
                // 여러 줄 입력창 안에서 세로 스크롤할 때 바깥 창 드래그와 겹치지 않게 한다.
                v.parent?.requestDisallowInterceptTouchEvent(event.action != MotionEvent.ACTION_UP && event.action != MotionEvent.ACTION_CANCEL)
                false
            }
        }
        // 여러 줄을 붙여넣어도 입력창이 아래로 늘어나 버튼이 키보드에 가리지 않도록 높이를 고정하고 내부 스크롤한다.
        bulkPanel.addView(etBulk, lp(ViewGroup.LayoutParams.MATCH_PARENT, px(96), top = 6))
        tvBulkErr = label("", 11.5f, "#F87171").apply { visibility = View.GONE }
        bulkPanel.addView(tvBulkErr, lp(top = 4))

        val bulkActions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPaste = label(T.a.giftPasteBtn, 12f, "#E2E8F0", bold = true).apply {
            gravity = Gravity.CENTER
            background = box("#1E293B", 9, "#334155")
            setOnClickListener { hideKeyboard(); pasteIntoBulk() }
        }
        val btnApplyBulk = label(T.a.giftApplyBulkBtn, 12f, "#38BDF8", bold = true).apply {
            gravity = Gravity.CENTER
            background = box("#172135", 9, "#38BDF8")
            setOnClickListener { hideKeyboard(); applyBulk(switchToList = true) }
        }
        bulkActions.addView(btnPaste, LinearLayout.LayoutParams(0, px(36), 1f))
        bulkActions.addView(btnApplyBulk, LinearLayout.LayoutParams(0, px(36), 1f).apply { marginStart = px(6) })
        bulkPanel.addView(bulkActions, lp(top = 8))
        container.addView(bulkPanel, lp())

        // 5. 하단 초록 주 버튼: 쿠폰 받으러 가기
        btnOpenWeb = label("", 13.5f, "#FFFFFF", bold = true).apply {
            gravity = Gravity.CENTER
            background = box("#10B981", 12)
            setOnClickListener {
                vibrate(25)
                hideKeyboard()
                if (bulkMode && !applyBulk(switchToList = false)) return@setOnClickListener
                onOpenWeb()
            }
        }
        container.addView(btnOpenWeb, lp(ViewGroup.LayoutParams.MATCH_PARENT, px(44), top = 10))

        setBulkMode(false)
        renderList()
    }

    /** 마지막 저장 서버 → 목록 마지막 서버 → 소속 서버 순으로 기본 서버 번호를 돌려준다. */
    private fun preferredServer(): String = GiftCodeAccounts.defaultServer(
        lastSaved = prefs().getString(GiftCodeAccounts.PREF_LAST_SERVER, null),
        accounts = accounts,
        groupServer = defaultServerProvider(),
    )

    private fun readClipboard(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
    }

    /** 쿠폰 탭이 보일 때마다 최신 목록·기본 서버·활성 코드 미리보기를 맞춘다. */
    fun onTabShown() {
        accounts = GiftCodeAccounts.decode(prefs().getString(GiftCodeAccounts.PREF_KEY, null))
        val def = preferredServer()
        if (def.isNotEmpty() && (etServer.text.isNullOrBlank() || etServer.text.toString() == defaultServerProvider().trim())) {
            etServer.setText(def)
        }
        renderList()
        if (!activeCodesFetched) {
            activeCodesFetched = true
            tvActiveTitle.text = "● " + T.a.giftActiveLoading
            GiftCodeActivity.fetchActiveCodesAsync { codes ->
                activeCodes = codes
                renderActiveCodes()
            }
        } else {
            renderActiveCodes()
        }
    }

    private fun renderActiveCodes() {
        if (activeCodes.isNotEmpty()) {
            tvActiveTitle.text = "● " + T.a.giftActiveCount(activeCodes.size)
            tvActiveTitle.setTextColor(Color.parseColor("#34D399"))
            tvActiveCodes.text = activeCodes.joinToString(" · ")
            tvActiveCodes.visibility = View.VISIBLE
        } else {
            tvActiveTitle.text = "● " + T.a.giftActiveHint
            tvActiveTitle.setTextColor(Color.parseColor("#94A3B8"))
            tvActiveCodes.visibility = View.GONE
        }
    }

    private fun darkInput(hintText: String, inputType: Int, maxLen: Int) = EditText(context).apply {
        background = box("#0B1220", 8, "#334155")
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        hint = hintText
        textSize = 12f
        this.inputType = inputType
        isSingleLine = true
        filters = arrayOf(InputFilter.LengthFilter(maxLen))
        setPadding(px(8), 0, px(8), 0)
    }

    /** 입력창 포커스를 해제하고 화면 아래 키보드를 내린다. */
    fun hideKeyboard() {
        try {
            if (::etId.isInitialized) etId.clearFocus()
            if (::etServer.isInitialized) etServer.clearFocus()
            if (::etName.isInitialized) etName.clearFocus()
            if (::etBulk.isInitialized) etBulk.clearFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(container.windowToken, 0)
        } catch (_: Exception) { }
    }

    private fun setBulkMode(bulk: Boolean) {
        hideKeyboard()
        bulkMode = bulk
        singlePanel.visibility = if (bulk) View.GONE else View.VISIBLE
        bulkPanel.visibility = if (bulk) View.VISIBLE else View.GONE
        btnSubSingle.background = if (bulk) null else box("#2563EB", 8)
        btnSubSingle.setTextColor(Color.parseColor(if (bulk) "#94A3B8" else "#FFFFFF"))
        btnSubBulk.background = if (bulk) box("#2563EB", 8) else null
        btnSubBulk.setTextColor(Color.parseColor(if (bulk) "#FFFFFF" else "#94A3B8"))
        tvSingleErr.visibility = View.GONE
        tvBulkErr.visibility = View.GONE
        if (bulk) {
            etBulk.setText(GiftCodeAccounts.formatLines(accounts))
            etBulk.setSelection(etBulk.text.length)
        }
    }

    private fun saveAccounts(next: List<GiftCodeAccount>, lastServer: String? = null) {
        accounts = next
        val editor = prefs().edit().putString(GiftCodeAccounts.PREF_KEY, GiftCodeAccounts.encode(next))
        val serverToRemember = lastServer?.trim().takeIf { GiftCodeAccounts.isValidServer(it) }
            ?: next.lastOrNull()?.server?.takeIf { GiftCodeAccounts.isValidServer(it) }
        if (serverToRemember != null) {
            editor.putString(GiftCodeAccounts.PREF_LAST_SERVER, serverToRemember)
            if (etServer.text?.toString()?.trim() != serverToRemember) {
                etServer.setText(serverToRemember)
            }
        }
        editor.apply()
        renderList()
    }

    private fun onAddSingle() {
        vibrate(20)
        val enteredServer = etServer.text?.toString()?.trim().orEmpty()
        val (next, err) = GiftCodeAccounts.add(
            accounts,
            etId.text?.toString(),
            enteredServer,
            etName.text?.toString(),
        )
        if (err != null) {
            tvSingleErr.text = err
            tvSingleErr.visibility = View.VISIBLE
            return
        }
        tvSingleErr.visibility = View.GONE
        etId.setText("")
        etName.setText("")
        hideKeyboard()
        saveAccounts(next, lastServer = enteredServer)
    }

    /** 클립보드에서 '플레이어ID 서버 이름'(1줄·여러 줄)을 바로 읽어 기존 목록에 합친다. */
    private fun onQuickPaste() {
        vibrate(20)
        hideKeyboard()
        val clip = readClipboard()
        if (clip.isEmpty()) {
            toast(T.a.giftClipboardEmpty)
            return
        }
        val fallback = etServer.text?.toString()?.trim().takeIf { GiftCodeAccounts.isValidServer(it) } ?: preferredServer()
        val res = GiftCodeAccounts.mergeBulk(accounts, clip, fallback)
        if (res.error != null) {
            tvSingleErr.text = res.error
            tvSingleErr.visibility = View.VISIBLE
            return
        }
        tvSingleErr.visibility = View.GONE
        if (res.added == 0) {
            toast(T.a.giftAllDup)
            return
        }
        saveAccounts(res.accounts, lastServer = res.accounts.lastOrNull()?.server)
        toast(T.a.giftAddedBulk(res.added, res.skippedDup))
    }

    private fun pasteIntoBulk() {
        vibrate(15)
        val clip = readClipboard()
        if (clip.isEmpty()) {
            toast(T.a.giftClipboardEmpty)
            return
        }
        val cur = etBulk.text?.toString()?.trimEnd().orEmpty()
        etBulk.setText(if (cur.isEmpty()) clip else "$cur\n$clip")
        etBulk.setSelection(etBulk.text.length)
    }

    private fun applyBulk(switchToList: Boolean): Boolean {
        val parsed = GiftCodeAccounts.parseBulk(etBulk.text?.toString(), preferredServer())
        if (parsed.error != null) {
            tvBulkErr.text = parsed.error
            tvBulkErr.visibility = View.VISIBLE
            return false
        }
        tvBulkErr.visibility = View.GONE
        saveAccounts(parsed.accounts, lastServer = parsed.accounts.lastOrNull()?.server)
        if (switchToList) {
            setBulkMode(false)
            toast(T.a.giftSavedBulk(parsed.accounts.size))
        }
        return true
    }

    private fun renderList() {
        tvCount.text = T.a.giftCountCap(accounts.size, GiftCodeAccounts.MAX_ACCOUNTS)
        btnOpenWeb.text = T.a.giftOpenWeb(accounts.size)
        listRows.removeAllViews()
        if (accounts.isEmpty()) {
            val empty = label(T.a.giftEmptyList, 11.5f, "#94A3B8").apply {
                gravity = Gravity.CENTER
                background = box("#172135", 10, "#26344D")
                setPadding(px(10), px(14), px(10), px(14))
            }
            listRows.addView(empty, lp())
            return
        }
        accounts.forEachIndexed { idx, item ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = box("#1E293B", 10, "#334155")
                setPadding(px(10), px(7), px(6), px(7))
            }
            val info = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            info.addView(label("${item.playerId} · ${item.server}", 12f, "#FFFFFF", bold = true))
            if (item.name.isNotEmpty()) {
                info.addView(label(item.name, 11f, "#94A3B8").apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val del = label(T.a.delete, 11.5f, "#F87171", bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(px(8), px(6), px(8), px(6))
                setOnClickListener {
                    vibrate(15)
                    saveAccounts(GiftCodeAccounts.remove(accounts, idx))
                }
            }
            row.addView(del, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            listRows.addView(row, lp(top = if (idx == 0) 0 else 5))
        }
    }
}
