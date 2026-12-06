package com.sejun.autoclicker

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GiftCodeAccountsTest {
    @After fun resetLang() = T.set(StrKo)

    @Test fun `플레이어 ID와 서버 번호 검증 규칙이 wosrewards와 같다`() {
        assertTrue(GiftCodeAccounts.isValidId("123456"))
        assertTrue(GiftCodeAccounts.isValidId("1234567890"))
        assertFalse(GiftCodeAccounts.isValidId("12345"))
        assertFalse(GiftCodeAccounts.isValidId("12345678901"))
        assertFalse(GiftCodeAccounts.isValidId("1234ab"))

        assertTrue(GiftCodeAccounts.isValidServer("1"))
        assertTrue(GiftCodeAccounts.isValidServer("2000"))
        assertTrue(GiftCodeAccounts.isValidServer("12345"))
        assertFalse(GiftCodeAccounts.isValidServer(""))
        assertFalse(GiftCodeAccounts.isValidServer("123456"))
        assertFalse(GiftCodeAccounts.isValidServer("20a0"))
    }

    @Test fun `한 건 추가 시 중복·형식 오류·최대 50명 한도를 막는다`() {
        val (list1, err1) = GiftCodeAccounts.add(emptyList(), "184290312", "2000", "본캐, 테스트")
        assertNull(err1)
        assertEquals(1, list1.size)
        assertEquals("본캐 테스트", list1[0].name)

        // 중복 ID 거절
        val (listDup, errDup) = GiftCodeAccounts.add(list1, "184290312", "2000", "중복")
        assertEquals(list1, listDup)
        assertEquals(T.a.giftErrDup, errDup)

        // 잘못된 ID / 서버 거절
        assertEquals(T.a.giftErrId, GiftCodeAccounts.add(list1, "123", "2000", "").second)
        assertEquals(T.a.giftErrServer, GiftCodeAccounts.add(list1, "209114582", "", "").second)

        // 50명 가득 찬 경우 거절
        val full = (1..GiftCodeAccounts.MAX_ACCOUNTS).map { i ->
            GiftCodeAccount((1000000 + i).toString(), "2000", "")
        }
        val (_, errFull) = GiftCodeAccounts.add(full, "9999999", "2000", "초과")
        assertEquals(T.a.giftErrFull(GiftCodeAccounts.MAX_ACCOUNTS), errFull)
    }

    @Test fun `여러 줄 붙여넣기는 쉼표·탭·공백과 기본 서버를 처리한다`() {
        val input = """
            184290312, 2000, 본캐
            209114582	2001	부캐 1

            331048219
            184290312, 2000, 중복무시
            441122334 2002 연맹원 A
        """.trimIndent()

        val res = GiftCodeAccounts.parseBulk(input, defaultServer = "2000")
        assertNull(res.error)
        assertEquals(4, res.accounts.size)
        assertEquals(GiftCodeAccount("184290312", "2000", "본캐"), res.accounts[0])
        assertEquals(GiftCodeAccount("209114582", "2001", "부캐 1"), res.accounts[1])
        assertEquals(GiftCodeAccount("331048219", "2000", ""), res.accounts[2])
        assertEquals(GiftCodeAccount("441122334", "2002", "연맹원 A"), res.accounts[3])
    }

    @Test fun `여러 줄 붙여넣기에서 잘못된 줄 번호를 알려 준다`() {
        val bad = "184290312, 2000\nabc, 2000"
        val res = GiftCodeAccounts.parseBulk(bad, defaultServer = "2000")
        assertNotNull(res.error)
        assertTrue(res.error!!.contains("2"))
        assertTrue(res.accounts.isEmpty())
    }

    @Test fun `입력칸 문자열 형식과 저장 형식 왕복이 일치한다`() {
        val list = listOf(
            GiftCodeAccount("184290312", "2000", "본캐"),
            GiftCodeAccount("209114582", "2001", ""),
        )
        assertEquals("184290312, 2000, 본캐\n209114582, 2001", GiftCodeAccounts.formatLines(list))

        val encoded = GiftCodeAccounts.encode(list)
        assertEquals(list, GiftCodeAccounts.decode(encoded))
        assertEquals(emptyList<GiftCodeAccount>(), GiftCodeAccounts.decode(""))
        assertEquals(list, GiftCodeAccounts.decode("broken\n$encoded\nbad\tline"))
    }

    @Test fun `언어에 따라 wosrewards 주소를 올바르게 만든다`() {
        assertEquals("https://wosrewards.com/?hl=ko", GiftCodeAccounts.urlFor("ko"))
        assertEquals("https://wosrewards.com/", GiftCodeAccounts.urlFor("en"))
        assertEquals("https://wosrewards.com/?hl=zh_CN", GiftCodeAccounts.urlFor("zh", "Hans", "CN"))
        assertEquals("https://wosrewards.com/?hl=zh_TW", GiftCodeAccounts.urlFor("zh", "Hant", "TW"))
        assertEquals("https://wosrewards.com/?hl=zh_TW", GiftCodeAccounts.urlFor("zh", "", "HK"))
        assertEquals("https://wosrewards.com/?hl=ko", GiftCodeAccounts.urlFor("ja"))
        assertEquals("https://wosrewards.com/addgiftcode?hl=ko", GiftCodeAccounts.urlFor("ko", path = "addgiftcode"))
        assertEquals("https://wosrewards.com/taskstatus", GiftCodeAccounts.urlFor("en", path = "/taskstatus"))
    }

    @Test fun `wosrewards 내부 주소와 홈 화면을 구분한다`() {
        assertTrue(GiftCodeAccounts.isWosRewardsUrl("https://wosrewards.com/?hl=ko"))
        assertTrue(GiftCodeAccounts.isWosRewardsUrl("https://www.wosrewards.com/taskstatus"))
        assertFalse(GiftCodeAccounts.isWosRewardsUrl("https://lordrushrewards.com/"))
        assertFalse(GiftCodeAccounts.isWosRewardsUrl("https://evilwosrewards.com/"))
        assertFalse(GiftCodeAccounts.isWosRewardsUrl(null))

        assertTrue(GiftCodeAccounts.isHomePage("https://wosrewards.com/"))
        assertTrue(GiftCodeAccounts.isHomePage("https://wosrewards.com/?hl=ko"))
        assertTrue(GiftCodeAccounts.isHomePage("https://www.wosrewards.com/?hl=zh_CN#redeem"))
        assertFalse(GiftCodeAccounts.isHomePage("https://wosrewards.com/taskstatus"))
        assertFalse(GiftCodeAccounts.isHomePage("https://wosrewards.com/addgiftcode?hl=ko"))
    }

    @Test fun `wosrewards 홈 HTML에서 활성 기프트 코드를 뽑아낸다`() {
        val jsonLdHtml = """
            <script type="application/ld+json">
            {
              "@type": "ItemList",
              "name": "Active Whiteout Survival Gift Codes",
              "itemListElement": [
                { "@type": "ListItem", "position": 1, "name": "NinjaDay", "item": { "name": "NinjaDay" } },
                { "@type": "ListItem", "position": 2, "name": "HelloDecember", "item": { "name": "HelloDecember" } },
                { "@type": "ListItem", "position": 3, "name": "gogoWOS", "item": { "name": "gogoWOS" } }
              ]
            }
            </script>
        """.trimIndent()
        assertEquals(listOf("NinjaDay", "HelloDecember", "gogoWOS"), GiftCodeAccounts.parseActiveCodes(jsonLdHtml))

        val fallbackHtml = """
            <ul class="codes">
              <li class="code"><div class="code-top">Live</div><h3>WOS27TGS</h3></li>
              <li class="code"><div class="code-top">Live</div><h3>gogoWOS</h3></li>
            </ul>
        """.trimIndent()
        assertEquals(listOf("WOS27TGS", "gogoWOS"), GiftCodeAccounts.parseActiveCodes(fallbackHtml))
    }

    @Test fun `자동 채우기 스크립트는 따옴표와 줄바꿈을 안전하게 이스케이프한다`() {
        val js = GiftCodeAccounts.buildAutoFillScript("184290312, 2000, \"A\"\n209114582, 2000")
        assertTrue(js.contains("""\"A\"""" + """\n209114582"""))
        assertTrue(js.contains("getElementById('paragraph')"))
        assertTrue(js.contains("dispatchEvent(new Event('input'"))
        assertTrue(js.contains("color-theme"))
    }

    @Test fun `기본 서버 번호는 마지막 저장 번호를 최우선으로 쓰고 없으면 소속 서버를 쓴다`() {
        val list = listOf(GiftCodeAccount("184290312", "3982", "본캐"))
        // 1순위: 마지막 저장 번호
        assertEquals("4001", GiftCodeAccounts.defaultServer("4001", list, "1121"))
        // 2순위: 목록 마지막 항목 서버
        assertEquals("3982", GiftCodeAccounts.defaultServer(null, list, "1121"))
        // 3순위: 처음엔 소속 서버
        assertEquals("1121", GiftCodeAccounts.defaultServer(null, emptyList(), "1121"))
        // 모두 없으면 빈 값
        assertEquals("", GiftCodeAccounts.defaultServer("", emptyList(), ""))
    }

    @Test fun `일괄 붙여넣기 합치기는 기존 목록을 유지하고 중복을 건너뛰며 슬래시와 공백을 모두 받는다`() {
        val existing = listOf(GiftCodeAccount("184290312", "3982", "본캐"))
        val pasted = """
            184290312 3982 본캐
            209114582 3982 부캐1
            331048219 / 3982 / 연맹원A
            441122334 | 3983 | 연맹원B
        """.trimIndent()
        val res = GiftCodeAccounts.mergeBulk(existing, pasted, defaultServer = "3982")
        assertNull(res.error)
        assertEquals(3, res.added)
        assertEquals(1, res.skippedDup)
        assertEquals(4, res.accounts.size)
        assertEquals(GiftCodeAccount("209114582", "3982", "부캐1"), res.accounts[1])
        assertEquals(GiftCodeAccount("331048219", "3982", "연맹원A"), res.accounts[2])
        assertEquals(GiftCodeAccount("441122334", "3983", "연맹원B"), res.accounts[3])
    }
}
