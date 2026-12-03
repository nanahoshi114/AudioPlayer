package com.nanahoshi.audioplayer.dlsite

import com.nanahoshi.audioplayer.data.toHttps
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DlsitePageParseTest {
    @Test
    fun signExpirySupportsSecondsMillisIsoAndLocalTimestampsWithSafetyBoundaries() {
        val now = Instant.parse("2026-11-30T00:00:00Z").toEpochMilli()
        val expires = now + 120_000L
        for (value in listOf(
            JsonPrimitive(expires / 1000), JsonPrimitive((expires / 1000).toString()),
            JsonPrimitive(expires), JsonPrimitive(expires.toString()),
            JsonPrimitive("2026-11-30T00:02:00Z"), JsonPrimitive("2026-11-30T09:02:00+09:00"),
            JsonPrimitive("2026-11-29T19:02:00-05:00"),
            JsonPrimitive("2026-11-30 00:02:00"), JsonPrimitive("2026-11-30 09:02:00"),
        )) {
            assertEquals(value.toString(), now + 60_000L, DlsiteClient.parseSignExpiresAtMs(value, now))
        }
        for (value in listOf(null, JsonNull, JsonPrimitive("invalid"), JsonPrimitive(-10), JsonPrimitive(now + 60_000L))) {
            assertNull(DlsiteClient.parseSignExpiresAtMs(value, now))
        }
        assertEquals(now + 900_000L, DlsiteClient.parseSignExpiresAtMs(JsonPrimitive(Long.MAX_VALUE), now))
    }

    @Test
    fun metaDescriptionDecodesTextAndRemovesTheStoreSuffix() {
        val html = """<meta name="description" content="A &amp; B 「DLsite store description">"""
        assertEquals("A & B", DlsiteClient.parseMetaDescription(html))
        assertEquals("", DlsiteClient.parseMetaDescription("<title>Work</title>"))
    }

    @Test
    fun fullIntroDecodesNuxtReferencesAndFallsBackForCyclesOrMissingIntroductions() {
        val nuxt = """
            <script id="__NUXT_DATA__" type="application/json">
            [{"data":1,"cycle":0},["ShallowReactive",2],{"introductions":3},
             [4,9],{"title":5,"body":6},"Section",[7],{"intro":8},
             "First &amp; second<br/>Next <b>line</b>",{"title":10,"body":11},
             "Another",[12],{"intro":13},"Last"]
            </script>
            <div class="work_parts_container">Legacy intro</div>
        """.trimIndent()
        assertEquals("Section\nFirst & second\nNext line\n\nAnother\nLast", DlsiteClient.parseFullIntro(nuxt))
        val legacy = """<div class="work_parts_container"><p>Paragraph one<br>Second line</p><p>Paragraph two</p></div>"""
        assertEquals("Paragraph one\nSecond line\nParagraph two", DlsiteClient.parseFullIntro(legacy))
        val cyclic = """<script id="__NUXT_DATA__">[{"introductions":1},[1]]</script>"""
        assertEquals("Paragraph one\nSecond line\nParagraph two", DlsiteClient.parseFullIntro(cyclic + legacy))
        val duplicate = """<meta name="description" content="Same"><div class="work_parts_container">Same</div>"""
        assertEquals("", DlsiteClient.parseFullIntro(duplicate))
    }

    @Test
    fun webLanguageEditionsPreferClickableLinksAndOtherwiseDecodeNuxt() {
        val nuxt = """
            <script id="__NUXT_DATA__">
            [{"data":1},[2],{"language_editions":3},[4],{"product_id":5,"display_label":6,"lang":7},
             "RJ000012","English",[8],"ENG"]
            </script>
        """.trimIndent()
        val legacy = """
            <div class="c-workEdition"><div class="c-workEdition__list">
              <a class="c-workEdition__item--language" data-lang="JPN" href="/girls/work/=/product_id/rj000011.html">
                <span class="c-workEdition__itemLabel"> Japanese &amp; original </span>
              </a>
              <a class="c-workEdition__item--language" href="/invalid">Invalid</a>
              <a href="/girls/work/=/product_id/RJ000013.html">Other link</a>
            </div></div>
        """.trimIndent()
        assertEquals(listOf(DlsiteLanguageEdition("RJ000011", "JPN", "Japanese & original")),
            DlsiteClient.parseWebLanguageEditions(legacy + nuxt))
        assertEquals(listOf(DlsiteLanguageEdition("RJ000012", "ENG", "English")),
            DlsiteClient.parseWebLanguageEditions(nuxt))
    }

    @Test
    fun webLanguageEditionsIgnoreLegacyWorkNumbersInLinksAndNuxtData() {
        val allowed = listOf("RJ000012", "VJ000013", "BJ000014")
        val worknos = allowed + listOf("RE000012", "VE000013", "BE000014")
        val links = worknos.joinToString("") { workno ->
            """<a class="c-workEdition__item--language" href="/maniax/work/=/product_id/$workno.html">$workno</a>"""
        }
        val nuxtItems = worknos.joinToString(",") { workno -> """{"product_id":"$workno"}""" }
        val linkMarkup = """<div class="c-workEdition"><div class="c-workEdition__list">$links</div></div>"""
        val nuxtMarkup = """<script id="__NUXT_DATA__">{"language_editions":[$nuxtItems]}</script>"""
        for (markup in listOf(linkMarkup, nuxtMarkup)) {
            assertEquals(allowed, DlsiteClient.parseWebLanguageEditions(markup).map { it.workno })
        }
    }

    @Test
    fun protocolRelativeUrlsBecomeHttps() {
        assertEquals(
            "https://img.dlsite.jp/modpub/images2/work/doujin/RJ01015000/RJ01014447_img_smp1.jpg",
            "//img.dlsite.jp/modpub/images2/work/doujin/RJ01015000/RJ01014447_img_smp1.jpg".toHttps(),
        )
    }

    @Test
    fun padsShortWorknoForChobit() {
        assertEquals("RJ01014447", DlsiteClient.worknoCandidates("RJ1014447")[1])
    }

    @Test
    fun readsChobitSampleTracks() {
        val html = """
            <ol>
              <li data-title="03 sample"
                            data-src="//file.chobit.cc/contents/2301/track_001.m4a"
                            data-playtime="10:11"
              ></li>
            </ol>
        """.trimIndent()
        val tracks = DlsiteClient.parseChobit(html, "https://chobit.cc/embed/4sho1/1f419puv", null)
        assertEquals(1, tracks.size)
        assertEquals("03 sample", tracks[0].title)
        assertEquals("https://file.chobit.cc/contents/2301/track_001.m4a", tracks[0].remoteUrl)
        assertEquals(611_000L, tracks[0].durationMs)
        assertTrue(tracks[0].referer.startsWith("https://chobit.cc/"))
    }

    @Test
    fun searchCardsKeepVoiceWorksAndTheirNames() {
        val html = """
            <div class="work_category type_SOU" data-list_item_product_id="RJ01714767">
              <div class="work_thumb"><img data-src="//img.dlsite.jp/cover.jpg" alt="封面"></div>
              <dt class="work_name"><a href="/work">本当のタイトル</a></dt>
              <dd class="maker_name"><a href="/circle">サークル</a></dd>
              <dd class="author"><a href="/va">声优A</a><a href="/va">声优B</a></dd>
            </div>
            <div class="work_category type_RPG" data-list_item_product_id="RJ01000001">
              <dt class="work_name"><a title="某游戏">某游戏</a></dt>
            </div>
            <div class="work_category type_MNG" data-list_item_product_id="RJ01000002">
              <dt class="work_name"><a title="某漫画">某漫画</a></dt>
            </div>
            <div class="work_category type_SOU" data-list_item_product_id="RJ02000003">
              <dt class="work_name">
                <div class="work_name_head"><span class="icon">R</span></div>
                <a href="/nested">嵌套标题</a>
              </dt>
              <dd class="maker_name"><a href="/circle">嵌套社团</a></dd>
            </div>
            <div class="search_result_img_box_inner" data-list_item_product_id="RJ01014447">
              <div class="work_thumb_inner"><img src="https://img.dlsite.jp/old.jpg"></div>
              <dt class="work_name"><a title="旧版标题" href="/old">旧版标题</a></dt>
              <dd class="maker_name"><a>旧社团</a></dd>
            </div>
        """.trimIndent()
        val cards = DlsiteClient.parseSearchCards(html)
        assertEquals(listOf("RJ01714767", "RJ02000003", "RJ01014447"), cards.map { it.workno })
        assertEquals("本当のタイトル", cards[0].title)
        assertEquals("サークル", cards[0].circle)
        assertEquals(listOf("声优A", "声优B"), cards[0].vas)
        assertEquals("https://img.dlsite.jp/cover.jpg", cards[0].coverUrl)
        assertEquals("旧版标题", cards[2].title)
        assertEquals("旧社团", cards[2].circle)
        assertEquals("嵌套标题", cards[1].title)
        assertEquals("嵌套社团", cards[1].circle)
    }

    @Test
    fun searchCardsDecodeEntitiesAndUseNestedTypeClassesAndImageAlt() {
        val html = """
            <ul id="search_result_img_box">
              <li data-product_id="RJ01111111">
                <div class="work_category type_SOU">
                  <div class="work_thumb_inner"><img src="//img.dlsite.jp/a.jpg" alt="封面 &amp; 说明"></div>
                  <dl>
                    <dt class="work_name"><a title="A &amp; B &#39;C&#39;">A &amp; B &#39;C&#39;</a></dt>
                    <dd class="maker_name"><a>社团 &lt;One&gt;</a></dd>
                    <dd class="author"><a>声优 &amp; 一</a><a>声优 &amp; 二</a></dd>
                  </dl>
                </div>
              </li>
              <li data-product_id="RJ02222222">
                <div class="work_category type_RPG"><dt class="work_name"><a>游戏</a></dt></div>
              </li>
              <li data-product_id="RJ03333333">
                <div class="work_thumb_inner"><img src="//img.dlsite.jp/b.jpg" alt="仅封面标题"></div>
              </li>
            </ul>
        """.trimIndent()
        val cards = DlsiteClient.parseSearchCards(html)
        assertEquals(listOf("RJ01111111", "RJ03333333"), cards.map { it.workno })
        assertEquals("A & B 'C'", cards[0].title)
        assertEquals("社团 <One>", cards[0].circle)
        assertEquals(listOf("声优 & 一", "声优 & 二"), cards[0].vas)
        assertEquals("https://img.dlsite.jp/a.jpg", cards[0].coverUrl)
        assertEquals("仅封面标题", cards[1].title)
        assertEquals("https://img.dlsite.jp/b.jpg", cards[1].coverUrl)
    }

    @Test
    fun workPageFieldsAndGalleryComeFromParsedElements() {
        val html = """
            <html>
              <head><title>RJ01111111</title></head>
              <body>
                <h1 id="work_name">标题 &amp; 副标题</h1>
                <div id="work_maker"><table><tr><td class="maker_name"><a href="/circle">社团 &lt;One&gt;</a></td></tr></table></div>
                <div class="product-slider-data">
                  <div data-src="//img.dlsite.jp/one.jpg"></div>
                  <div data-src="https://img.dlsite.jp/two.jpg"></div>
                </div>
                <div class="work_slider"><div data-src="//img.dlsite.jp/unrelated.jpg"></div></div>
              </body>
            </html>
        """.trimIndent()
        assertEquals("标题 & 副标题", DlsiteClient.titleOf(html))
        assertEquals("社团 <One>", DlsiteClient.circleOf(html))
        assertEquals(
            listOf("https://img.dlsite.jp/one.jpg", "https://img.dlsite.jp/two.jpg"),
            DlsiteClient.galleryOf(html),
        )
        assertEquals(emptyList<String>(), DlsiteClient.galleryOf("<html><body><p>no gallery</p></body></html>"))
    }

    @Test
    fun chobitTracksDecodeEntitiesAndIgnoreUnsupportedExtensions() {
        val html = """
            <ol>
              <li data-title="A &amp; B" data-src="//file.chobit.cc/contents/a.m4a" data-playtime="1:00"></li>
              <li data-title="image" data-src="//file.chobit.cc/contents/a.jpg"></li>
              <li data-src="//file.chobit.cc/contents/b.MP3"></li>
            </ol>
        """.trimIndent()
        val tracks = DlsiteClient.parseChobit(html, "https://chobit.cc/embed/1/2", null)
        assertEquals(listOf("A & B", "试听"), tracks.map { it.title })
        assertEquals(60_000L, tracks[0].durationMs)
        assertEquals(0L, tracks[1].durationMs)
    }

    @Test
    fun keepsPlayAccessCookiesWithTheLoginCookie() {
        val header = DlsiteClient.playAccessCookie(
            "dl_session=abc",
            listOf("CloudFront-Policy=policy", "CloudFront-Signature=sign"),
        )
        assertTrue(header.contains("dl_session=abc"))
        assertTrue(header.contains("CloudFront-Policy=policy"))
        assertTrue(header.contains("CloudFront-Signature=sign"))
    }
}
