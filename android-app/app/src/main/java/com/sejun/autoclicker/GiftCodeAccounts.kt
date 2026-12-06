package com.sejun.autoclicker

/** 기프트 코드 수령용 플레이어 정보 1건. wosrewards.com 입력 형식(ID, 서버, 이름)에 맞춘다. */
internal data class GiftCodeAccount(
    val playerId: String,
    val server: String,
    val name: String = "",
)

internal data class GiftBulkResult(
    val accounts: List<GiftCodeAccount>,
    val error: String?,
)

internal data class GiftMergeResult(
    val accounts: List<GiftCodeAccount>,
    val added: Int,
    val skippedDup: Int,
    val error: String?,
)

/**
 * 기프트 코드 플레이어 ID 목록의 규칙·저장 형식·wosrewards.com 연동 도우미.
 * 안드로이드 클래스를 쓰지 않아 단위 테스트가 가능하다.
 */
internal object GiftCodeAccounts {
    const val PREF_KEY = "gift_code_accounts"
    const val PREF_LAST_SERVER = "gift_code_last_server"
    const val MAX_ACCOUNTS = 50
    const val MAX_NAME = 24
    const val HOST = "wosrewards.com"

    private val ID_REGEX = Regex("^\\d{6,10}$")
    private val SERVER_REGEX = Regex("^\\d{1,5}$")
    private val CODE_TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{3,32}$")
    private val JSON_LD_LIST_REGEX = Regex(
        """"@type"\s*:\s*"ItemList"[\s\S]*?"itemListElement"\s*:\s*\[([\s\S]*?)\]""",
    )
    private val JSON_ITEM_NAME_REGEX = Regex(""""@type"\s*:\s*"ListItem"[\s\S]*?"name"\s*:\s*"([^"]+)"""")
    private val CODE_LI_REGEX = Regex("""<li\s+class="code"[\s\S]*?<h3>\s*([A-Za-z0-9_-]{3,32})\s*</h3>""")

    /** 쉼표·탭·줄바꿈을 빼고 최대 길이로 정리한다(입력 형식과 저장 형식을 깨지 않게). */
    fun cleanName(raw: String?): String =
        (raw ?: "")
            .replace(',', ' ')
            .replace('\t', ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_NAME)
            .trim()

    fun isValidId(raw: String?): Boolean = ID_REGEX.matches(raw?.trim().orEmpty())

    fun isValidServer(raw: String?): Boolean = SERVER_REGEX.matches(raw?.trim().orEmpty())

    /**
     * 서버 입력칸 기본값 우선순위:
     * 1. 마지막으로 저장한 서버 번호([lastSaved])
     * 2. 저장된 목록의 마지막 항목 서버 번호
     * 3. 아직 한 번도 저장한 적이 없으면 소속 서버 번호([groupServer])
     */
    fun defaultServer(lastSaved: String?, accounts: List<GiftCodeAccount>, groupServer: String?): String = when {
        isValidServer(lastSaved) -> lastSaved!!.trim()
        isValidServer(accounts.lastOrNull()?.server) -> accounts.last().server.trim()
        isValidServer(groupServer) -> groupServer!!.trim()
        else -> ""
    }

    /** 한 건 추가할 때의 검사. 문제가 없으면 null, 있으면 사용자에게 보여 줄 안내 글. */
    fun validateAdd(rawId: String?, rawServer: String?, existing: List<GiftCodeAccount>): String? {
        val id = rawId?.trim().orEmpty()
        val server = rawServer?.trim().orEmpty()
        return when {
            !isValidId(id) -> T.a.giftErrId
            !isValidServer(server) -> T.a.giftErrServer
            existing.any { it.playerId == id } -> T.a.giftErrDup
            existing.size >= MAX_ACCOUNTS -> T.a.giftErrFull(MAX_ACCOUNTS)
            else -> null
        }
    }

    /** 목록 끝에 한 건을 더한다. 문제가 있으면 원래 목록과 오류 메시지를 함께 돌려준다. */
    fun add(
        existing: List<GiftCodeAccount>,
        rawId: String?,
        rawServer: String?,
        rawName: String?,
    ): Pair<List<GiftCodeAccount>, String?> {
        val err = validateAdd(rawId, rawServer, existing)
        if (err != null) return existing to err
        val item = GiftCodeAccount(rawId!!.trim(), rawServer!!.trim(), cleanName(rawName))
        return (existing + item) to null
    }

    fun remove(existing: List<GiftCodeAccount>, index: Int): List<GiftCodeAccount> =
        if (index in existing.indices) existing.filterIndexed { i, _ -> i != index } else existing

    /**
     * 여러 줄 붙여넣기 파싱:
     * - 쉼표/탭/슬래시/세로줄 구분: `184290312, 2000, 본캐` / `184290312 / 2000 / 본캐`
     * - 공백 구분 또는 ID만 적은 줄: `184290312 2000 본캐`, 서버가 비어 있으면 [defaultServer]를 채운다.
     * - 빈 줄과 중복 ID는 건너뛰고, 최대 [MAX_ACCOUNTS]개까지만 받는다.
     */
    fun parseBulk(text: String?, defaultServer: String = ""): GiftBulkResult {
        if (text.isNullOrBlank()) return GiftBulkResult(emptyList(), null)
        val fallbackServer = defaultServer.trim()
        val out = ArrayList<GiftCodeAccount>()
        val seen = HashSet<String>()
        val lines = text.split(Regex("\\r?\\n"))
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val rowNo = idx + 1
            val parts = if (line.contains(',') || line.contains('\t') || line.contains('/') || line.contains('|')) {
                line.split(Regex("[,\\t/|]")).map { it.trim() }
            } else {
                line.split(Regex("\\s+")).map { it.trim() }
            }
            val id = parts.getOrNull(0).orEmpty()
            val rawServer = parts.getOrNull(1).orEmpty().ifEmpty { fallbackServer }
            val name = cleanName(parts.drop(2).filter { it.isNotEmpty() }.joinToString(" "))
            if (!isValidId(id)) {
                return GiftBulkResult(emptyList(), T.a.giftErrLine(rowNo, T.a.giftErrId))
            }
            if (!isValidServer(rawServer)) {
                return GiftBulkResult(emptyList(), T.a.giftErrLine(rowNo, T.a.giftErrServer))
            }
            if (!seen.add(id)) continue
            if (out.size >= MAX_ACCOUNTS) break
            out.add(GiftCodeAccount(id, rawServer, name))
        }
        return GiftBulkResult(out, null)
    }

    /**
     * 클립보드의 한 줄 또는 여러 줄(`플레이어ID 서버 이름`)을 기존 목록에 일괄 추가한다.
     * 이미 있는 ID는 건너뛰고, 최대 [MAX_ACCOUNTS]개 한도를 지킨다.
     */
    fun mergeBulk(
        existing: List<GiftCodeAccount>,
        text: String?,
        defaultServer: String = "",
    ): GiftMergeResult {
        val parsed = parseBulk(text, defaultServer)
        if (parsed.error != null) return GiftMergeResult(existing, 0, 0, parsed.error)
        if (parsed.accounts.isEmpty()) return GiftMergeResult(existing, 0, 0, T.a.giftClipboardEmpty)
        val out = ArrayList(existing)
        val seen = existing.map { it.playerId }.toHashSet()
        var added = 0
        var skipped = 0
        for (item in parsed.accounts) {
            if (!seen.add(item.playerId)) {
                skipped++
                continue
            }
            if (out.size >= MAX_ACCOUNTS) break
            out.add(item)
            added++
        }
        if (added == 0 && skipped == 0 && existing.size >= MAX_ACCOUNTS) {
            return GiftMergeResult(existing, 0, 0, T.a.giftErrFull(MAX_ACCOUNTS))
        }
        return GiftMergeResult(out, added, skipped, null)
    }

    /** wosrewards.com 입력칸(#paragraph)에 바로 넣을 수 있는 문자열. */
    fun formatLines(list: List<GiftCodeAccount>): String = list.joinToString("\n") { a ->
        if (a.name.isNotEmpty()) "${a.playerId}, ${a.server}, ${a.name}"
        else "${a.playerId}, ${a.server}"
    }

    /** SharedPreferences 저장용(한 줄에 한 명, 탭 구분). */
    fun encode(list: List<GiftCodeAccount>): String = list.joinToString("\n") { a ->
        "${a.playerId}\t${a.server}\t${cleanName(a.name)}"
    }

    /** 깨진 줄이나 중복 ID는 건너뛰고 복원한다. */
    fun decode(raw: String?): List<GiftCodeAccount> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<GiftCodeAccount>()
        val seen = HashSet<String>()
        for (line in raw.split('\n')) {
            val p = line.split('\t')
            if (p.size < 2) continue
            val id = p[0].trim()
            val server = p[1].trim()
            val name = cleanName(p.getOrNull(2))
            if (!isValidId(id) || !isValidServer(server)) continue
            if (!seen.add(id)) continue
            out.add(GiftCodeAccount(id, server, name))
            if (out.size == MAX_ACCOUNTS) break
        }
        return out
    }

    /** 폰 언어에 맞춘 wosrewards.com 주소. 영어·간체·번체 외에는 한국어(?hl=ko). */
    fun urlFor(lang: String?, script: String? = null, region: String? = null, path: String = ""): String {
        val cleanPath = path.trimStart('/')
        val base = "https://$HOST/$cleanPath"
        val hl = when (lang) {
            "en" -> return base
            "zh" -> if (T.isTraditional(script, region)) "zh_TW" else "zh_CN"
            else -> "ko"
        }
        return "$base?hl=$hl"
    }

    /** 앱 안 창에서 그대로 따라갈 주소인지(wosrewards.com과 www 서브도메인만). */
    fun isWosRewardsUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val afterScheme = when {
            url.startsWith("https://", ignoreCase = true) -> url.substring(8)
            url.startsWith("http://", ignoreCase = true) -> url.substring(7)
            else -> return false
        }
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        return host == HOST || host == "www.$HOST"
    }

    /** 자동 채우기를 시도할 홈 화면인지(/ 또는 /?hl=... 형태). */
    fun isHomePage(url: String?): Boolean {
        if (!isWosRewardsUrl(url)) return false
        val afterScheme = url!!.substringAfter("://")
        val path = afterScheme.substringAfter('/', "").substringBefore('?').substringBefore('#')
        return path.isEmpty()
    }

    /** wosrewards.com 홈 HTML에서 현재 활성 기프트 코드 목록을 뽑아낸다. */
    fun parseActiveCodes(html: String): List<String> {
        if (html.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        val listBlock = JSON_LD_LIST_REGEX.find(html)?.groupValues?.get(1)
        if (listBlock != null) {
            for (m in JSON_ITEM_NAME_REGEX.findAll(listBlock)) {
                val code = m.groupValues[1].trim()
                if (CODE_TOKEN_REGEX.matches(code)) out.add(code)
            }
        }
        if (out.isEmpty()) {
            for (m in CODE_LI_REGEX.findAll(html)) {
                val code = m.groupValues[1].trim()
                if (CODE_TOKEN_REGEX.matches(code)) out.add(code)
            }
        }
        return out.toList()
    }

    /** JS 문자열 리터럴로 안전하게 감싼다(따옴표·줄바꿈·스크립트 종료 문자 방어). */
    fun jsQuote(text: String): String = buildString(text.length + 2) {
        append('"')
        for (ch in text) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '<' -> append("\\u003c")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> append(ch)
            }
        }
        append('"')
    }

    /** wosrewards.com을 앱과 같은 어두운 테마로 맞춘다. */
    fun buildDarkThemeScript(): String =
        "(function(){try{localStorage.setItem('color-theme','dark');var r=document.documentElement;r.classList.add('dark');r.setAttribute('data-theme','dark');}catch(e){}})();"

    /**
     * wosrewards.com 홈의 #paragraph 입력칸에 저장된 ID 목록을 채우고 검증 이벤트(input)를 발생시킨다.
     * 성공하면 "ok", 입력칸을 찾지 못하면 "missing"을 반환한다.
     */
    fun buildAutoFillScript(lines: String): String {
        val quoted = jsQuote(lines)
        return "(function(){" +
            "try{localStorage.setItem('color-theme','dark');var r=document.documentElement;r.classList.add('dark');r.setAttribute('data-theme','dark');}catch(e){}" +
            "var ta=document.getElementById('paragraph')||document.querySelector('textarea');" +
            "if(!ta)return 'missing';" +
            "ta.value=$quoted;" +
            "ta.dispatchEvent(new Event('input',{bubbles:true}));" +
            "ta.dispatchEvent(new Event('change',{bubbles:true}));" +
            "if(typeof window.renderCounter==='function'){try{window.renderCounter();}catch(e){}}" +
            "return 'ok';" +
            "})();"
    }
}
