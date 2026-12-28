package com.greenbugx.ansimuz.lyrics

import com.greenbugx.ansimuz.lyrics.parsers.GeniusHtmlParser
import com.greenbugx.ansimuz.lyrics.parsers.LrcParser
import com.greenbugx.ansimuz.lyrics.parsers.LyricsPlusParser
import com.greenbugx.ansimuz.lyrics.parsers.LyricsfileParser
import com.greenbugx.ansimuz.lyrics.parsers.QrcParser
import com.greenbugx.ansimuz.lyrics.parsers.TtmlParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParsersAndMatchingTest {
    @Test
    fun timestampsParseAllSupportedFormats() {
        assertEquals(0L, LyricsTimestamps.parseTimestampMs("00:00.00"))
        assertEquals(65_500L, LyricsTimestamps.parseTimestampMs("[01:05.50]"))
        assertEquals(3_661_250L, LyricsTimestamps.parseTimestampMs("01:01:01.250"))
        assertEquals(12_340L, LyricsTimestamps.parseTimestampMs("12.34s"))
        assertEquals(12_340L, LyricsTimestamps.parseTimestampMs("12340ms"))
        // 00:01:02:15 at 30fps = 62s + 0.5s = 62_500ms
        assertEquals(62_500L, LyricsTimestamps.parseTimestampMs("00:01:02:15", frameRate = 30.0))
    }

    @Test
    fun lrcParserHandlesStandardEnhancedMultiStampOffsetAndPlain() {
        val enhancedLrc =
            """
            [ti:Test Song]
            [offset:500]
            [00:10.00][00:40.00]<00:10.00>Hel<00:10.30>lo <00:10.60>world
            [00:15.00](ooh yeah)
            """.trimIndent()

        val (syncType, lines) = LrcParser.parse(enhancedLrc)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(3, lines.size)
        // Sorted chronologically with +500ms offset applied
        assertEquals(10_500L, lines[0].startMs)
        assertEquals(15_500L, lines[1].startMs)
        assertTrue(lines[1].isBackground)
        assertEquals(40_500L, lines[2].startMs)
        assertEquals("Hello world", lines[0].text)
        assertEquals(2, lines[0].words.size)
        assertEquals("Hello", lines[0].words[0].text)
        assertEquals(2, lines[0].words[0].syllables.size)
        assertEquals("Hel", lines[0].words[0].syllables[0].text)
        assertEquals(10_500L, lines[0].words[0].syllables[0].startMs)

        val plainText = "Line one\nLine two\n\nChorus line"
        val (plainType, plainLines) = LrcParser.parse(plainText)
        assertEquals(SyncType.PLAIN, plainType)
        assertEquals(listOf("Line one", "Line two", "", "Chorus line"), plainLines.map { it.text })
    }

    @Test
    fun ttmlParserExtractsWordTimingAgentsBodyOffsetRelativeSpansAndSkipsTranslations() {
        val ttml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:ttp="http://www.w3.org/ns/ttml#parameter"
                ttp:frameRate="30">
              <head>
                <metadata>
                  <ttm:agent xml:id="v1" type="person"/>
                  <ttm:agent xml:id="v2" type="other"/>
                </metadata>
              </head>
              <body begin="00:05.000">
                <div>
                  <p begin="00:10.000" end="00:14.000" ttm:agent="v1">
                    <span begin="00:10.000" end="00:10.500">Hel</span><span begin="00:10.500" end="00:11.000">lo</span>
                    <span begin="+1.200" end="+2.000">world</span>
                    <span ttm:role="x-translation">Hola mundo</span>
                  </p>
                  <p begin="00:15.000" ttm:agent="v2" ttm:role="x-bg">
                    <span begin="0.200" end="0.900">(echo)</span>
                    <span ttm:role="x-roman">eho</span>
                  </p>
                  <p begin="00:18.000" end="00:20.000" ttm:role="x-translation">
                    Ignored translated line
                  </p>
                </div>
              </body>
            </tt>
            """.trimIndent()

        val (syncType, lines) = TtmlParser.parse(ttml)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(2, lines.size)

        val first = lines[0]
        // bodyOffset 5000ms + pBegin 10000ms = 15000ms
        assertEquals(15_000L, first.startMs)
        assertEquals(19_000L, first.endMs)
        assertEquals(0, first.singer)
        assertFalse(first.isBackground)
        assertEquals("Hello world", first.text)
        assertEquals(2, first.words.size)
        assertEquals("Hello", first.words[0].text)
        assertEquals(2, first.words[0].syllables.size)
        assertEquals(15_000L, first.words[0].startMs)
        assertEquals(16_000L, first.words[0].endMs)
        assertEquals("world", first.words[1].text)
        assertEquals(16_200L, first.words[1].startMs)
        assertEquals(17_000L, first.words[1].endMs)

        val second = lines[1]
        assertEquals(20_000L, second.startMs)
        // Missing explicit end on p[1] -> filled gracefully or from spans
        assertNotNull(second.endMs)
        assertEquals(1, second.singer)
        assertTrue(second.isBackground)
        assertEquals("(echo)", second.text)
        assertEquals(20_200L, second.words[0].startMs)
        assertEquals(20_900L, second.words[0].endMs)

        val (badType, badLines) = TtmlParser.parse("<not valid xml")
        assertEquals(SyncType.PLAIN, badType)
        assertTrue(badLines.isEmpty())
    }

    @Test
    fun qrcParserDecodesXmlWrapperAndSyllableTimings() {
        val qrcXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <QrcInfos>
              <Lyric_1 LyricType="1" LyricContent="[1000,2500]Hel(1000,400)lo (1400,600)world&apos;s(2000,1500)"/>
            </QrcInfos>
            """.trimIndent()

        val (syncType, lines) = QrcParser.parse(qrcXml)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(1, lines.size)
        assertEquals("Hello world's", lines[0].text)
        assertEquals(1_000L, lines[0].startMs)
        assertEquals(3_500L, lines[0].endMs)
        assertEquals(2, lines[0].words.size)
        assertEquals("Hello", lines[0].words[0].text)
        assertEquals("world's", lines[0].words[1].text)
    }

    @Test
    fun lyricsPlusParserParsesSyllabusAgentsAndBackground() {
        val payload =
            JSONObject().apply {
                put(
                    "metadata",
                    JSONObject().apply {
                        put(
                            "agents",
                            JSONObject().apply {
                                put("v1", JSONObject().put("type", "person").put("alias", "Lead"))
                                put("v2", JSONObject().put("type", "background").put("alias", "Back"))
                            },
                        )
                    },
                )
                put(
                    "lyrics",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("time", 1200)
                                put("duration", 0)
                                put("element", JSONObject().put("singer", "Lead"))
                                put(
                                    "syllabus",
                                    JSONArray().apply {
                                        put(JSONObject().put("text", "Sing ").put("time", 1200).put("duration", 400))
                                        put(JSONObject().put("text", "now").put("time", 1600).put("duration", 500))
                                    },
                                )
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("time", 2400)
                                put("duration", 0)
                                put("text", "Next line")
                                put("element", JSONObject().put("singer", "Lead"))
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("time", 3000)
                                put("duration", 1000)
                                put("text", "(yeah)")
                                put("element", JSONObject().put("singer", "Back").put("type", "background"))
                            },
                        )
                    },
                )
            }

        val (syncType, lines) = LyricsPlusParser.parse(payload)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(3, lines.size)
        assertEquals("Sing now", lines[0].text)
        assertEquals(2100L, lines[0].endMs)
        assertEquals(2, lines[0].words.size)
        assertEquals("Next line", lines[1].text)
        assertEquals(3000L, lines[1].endMs)
        assertTrue(lines[2].isBackground)
        assertEquals("(yeah)", lines[2].text)
    }

    @Test
    fun geniusHtmlParserExtractsContainersStripsArtifactsAndDetectsSections() {
        val html =
            """
            <html>
              <body>
                <div data-lyrics-container="true">
                  [Verse 1]<br/>
                  Hello&#x27;s world<br/>
                  <span class="bg">(ooh)</span>
                  <button>Copy</button>
                  <script>alert(1)</script>
                  14You might also like<br/>
                  Last line 99Embed
                </div>
              </body>
            </html>
            """.trimIndent()

        val lines = GeniusHtmlParser.parseHtml(html)
        assertNotNull(lines)
        val nonEmpty = lines!!.filter { it.text.isNotEmpty() }
        assertTrue(nonEmpty.any { it.text == "[Verse 1]" })
        assertTrue(nonEmpty.any { it.text == "Hello's world" })
        assertTrue(nonEmpty.any { it.text == "(ooh)" && it.isBackground })
        assertTrue(nonEmpty.none { it.text.contains("You might also like") })
        assertTrue(nonEmpty.none { it.text.contains("Embed") })
        assertTrue(nonEmpty.none { it.text.contains("alert") })
        assertTrue(nonEmpty.any { it.text == "Last line" })
    }

    @Test
    fun titleCleaningSimilarityScoringAndCanonicalKeyWorkAsExpected() {
        assertEquals(
            "Chaleya",
            LyricsTextNormalizer.cleanTitleForSearch("Chaleya (From \"Jawan\") (Official Video)"),
        )
        assertEquals(
            "Blinding Lights",
            LyricsTextNormalizer.cleanTitleForSearch("Blinding Lights [Lyrics] (feat. Artist)"),
        )
        assertEquals(
            "Tum Hi Ho",
            LyricsTextNormalizer.cleanTitleForSearch("Tum Hi Ho - From \"Aashiqui 2\""),
        )

        val exactSim = LyricsTextNormalizer.computeSimilarity("Café Del Mar", "Cafe del Mar (Official Audio)")
        val mismatchSim = LyricsTextNormalizer.computeSimilarity("Completely Different Song", "Cafe del Mar")
        assertTrue(exactSim > 0.90)
        assertTrue(mismatchSim < 0.35)

        val keyA =
            LyricsTextNormalizer.buildCanonicalTrackKey(
                LyricsTrack(title = "Song (Official Video)", artist = "Artist A", durationMs = 180_400L),
            )
        val keyB =
            LyricsTextNormalizer.buildCanonicalTrackKey(
                LyricsTrack(title = "Song", artist = "Artist A", durationMs = 180_900L),
            )
        val keyOtherDur =
            LyricsTextNormalizer.buildCanonicalTrackKey(
                LyricsTrack(title = "Song", artist = "Artist A", durationMs = 200_000L),
            )
        assertEquals(keyA, keyB)
        assertNotEquals(keyA, keyOtherDur)
    }

    @Test
    fun lyricsfileParserParsesOfficialWordSyncedExampleAndIgnoresPlainBlock() {
        val yaml =
            """
            version: '1.0'

            metadata:
              title: 'Small Hours'
              artist: 'Example Artist'
              language: 'en'

            lines:
              - text: 'Stay until the morning'
                start_ms: 4200
                end_ms: 6800
                words:
                  - text: 'Stay '
                    start_ms: 4200
                    end_ms: 4800
                  - text: 'until '
                    start_ms: 4800
                    end_ms: 5400
                  - text: 'the '
                    start_ms: 5400
                    end_ms: 5750
                  - text: 'morning'
                    start_ms: 5750
                    end_ms: 6800
              - text: 'Lights fade out'
                start_ms: 7000
                end_ms: 9100
                words:
                  - text: 'Lights '
                    start_ms: 7000
                    end_ms: 7700
                  - text: 'fade '
                    start_ms: 7700
                    end_ms: 8300
                  - text: 'out'
                    start_ms: 8300
                    end_ms: 9100

            plain: |
              Stay until the morning
              - text: 'Plain decoy should be ignored'
              start_ms: 99999
            """.trimIndent()

        val parsed = LyricsfileParser.parse(yaml)
        assertNotNull(parsed)
        val (syncType, lines) = parsed!!
        assertEquals(SyncType.WORD, syncType)
        assertEquals(2, lines.size)

        val firstLine = lines[0]
        assertEquals("Stay until the morning", firstLine.text)
        assertEquals(4, firstLine.words.size)
        assertEquals("Stay", firstLine.words.first().text)
        assertEquals(4200L, firstLine.words.first().startMs)
        assertEquals(4800L, firstLine.words.first().endMs)
        assertEquals("morning", firstLine.words.last().text)
        assertEquals(5750L, firstLine.words.last().startMs)
        assertEquals(6800L, firstLine.words.last().endMs)

        val lastLine = lines[1]
        assertEquals(8300L, lastLine.words.last().startMs)
        assertEquals(9100L, lastLine.words.last().endMs)
    }

    @Test
    fun lyricsfileParserHandlesQuotedColonsHashesEscapedSingleQuotesAndWindowsLineEndings() {
        val yaml = (
            "version: '1.0'\r\n" +
                "# file comment\r\n" +
                "lines:\r\n" +
                "  # comment before line\r\n" +
                "  - text: 'Wait: It''s #1'\r\n" +
                "    start_ms: 1000 # inline comment\r\n" +
                "    end_ms: 2500\r\n" +
                "    words:\r\n" +
                "      - text: 'Wait: ' # word with colon inside quotes\r\n" +
                "        start_ms: 1000\r\n" +
                "      - text: \"It''s\"\r\n" +
                "        start_ms: 1500\r\n" +
                "      - text: '#1'\r\n" +
                "        start_ms: 2000\r\n" +
                "        end_ms: 2500\r\n"
        )

        val parsed = LyricsfileParser.parse(yaml)
        assertNotNull(parsed)
        val (syncType, lines) = parsed!!
        assertEquals(SyncType.WORD, syncType)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertEquals("Wait: It's #1", line.text)
        assertEquals(1000L, line.startMs)
        assertEquals(2500L, line.endMs)
        assertEquals(3, line.words.size)
        assertEquals("Wait:", line.words[0].text)
        // Missing end_ms on word 0 inferred from word 1 start_ms
        assertEquals(1500L, line.words[0].endMs)
        assertEquals("It's", line.words[1].text)
        assertEquals(2000L, line.words[1].endMs)
        assertEquals("#1", line.words[2].text)
        assertEquals(2500L, line.words[2].endMs)
    }

    @Test
    fun lyricsfileParserHandlesWordlessLinesBackgroundBracketsLastWordEndAndOutOfOrderSorting() {
        val yaml =
            """
            version: '1.0'
            lines:
              - text: 'Late line without words'
                start_ms: 8000
                end_ms: 9500
              - text: 'Intro'
                start_ms: 1000
                words:
                  - text: 'In'
                    start_ms: 1000
              - text: '(Ooh yeah)'
                start_ms: 3000
                end_ms: 4500
                words:
                  - text: '(Ooh '
                    start_ms: 3000
                  - text: 'yeah)'
                    start_ms: 3700
              - text: '（Full width echo）'
                start_ms: 5000
              - text: 'Unstamped start sorts to zero'
                end_ms: 900
            """.trimIndent()

        val parsed = LyricsfileParser.parse(yaml)
        assertNotNull(parsed)
        val (syncType, lines) = parsed!!
        assertEquals(SyncType.WORD, syncType)
        assertEquals(5, lines.size)

        // Sorted chronologically with missing start treated as 0
        assertEquals("Unstamped start sorts to zero", lines[0].text)
        assertEquals(listOf("Unstamped", "start", "sorts", "to", "zero"), lines[0].words.map { it.text })
        assertTrue(lines[0].words.all { it.startMs == null && it.endMs == null })

        // Missing end_ms on line inferred from next line start_ms
        assertEquals("Intro", lines[1].text)
        assertEquals(3000L, lines[1].endMs)

        // Background ASCII parens + missing end_ms on last word filled from line.end_ms (4500)
        assertEquals("(Ooh yeah)", lines[2].text)
        assertTrue(lines[2].isBackground)
        assertEquals(3700L, lines[2].words[0].endMs)
        assertEquals(4500L, lines[2].words[1].endMs)

        // Full-width bracket background + missing end_ms inferred from next line (8000)
        assertEquals("（Full width echo）", lines[3].text)
        assertTrue(lines[3].isBackground)
        assertEquals(8000L, lines[3].endMs)

        // Wordless timed line splits words by whitespace without timestamps
        assertEquals("Late line without words", lines[4].text)
        assertEquals(listOf("Late", "line", "without", "words"), lines[4].words.map { it.text })
        assertTrue(lines[4].words.all { it.startMs == null && it.endMs == null })

        // Line-only sync (no words block at all) yields SyncType.LINE
        val lineOnlyYaml =
            """
            lines:
              - text: 'City lights'
                start_ms: 1200
                end_ms: 3400
            """.trimIndent()
        val lineOnly = LyricsfileParser.parse(lineOnlyYaml)!!
        assertEquals(SyncType.LINE, lineOnly.first)
        assertEquals(
            listOf("City", "lights"),
            lineOnly.second
                .single()
                .words
                .map { it.text },
        )
    }

    @Test
    fun lyricsfileParserReturnsNullSafelyForInvalidBlankMissingLinesGarbageAndTruncatedInput() {
        assertEquals(null, LyricsfileParser.parse(null))
        assertEquals(null, LyricsfileParser.parse(""))
        assertEquals(null, LyricsfileParser.parse("   \r\n  "))
        assertEquals(null, LyricsfileParser.parse("version: '1.0'\nmetadata:\n  title: 'No lines'\nplain: |\n  Hello"))
        assertEquals(null, LyricsfileParser.parse("random ::: garbage === not yaml [[[["))
        assertEquals(null, LyricsfileParser.parse("lines: []\nplain: |\n  Empty sequence"))

        // Lines present but completely untimed -> returns null so provider falls back cleanly
        val untimed =
            """
            lines:
              - text: 'Untimed only'
              - text: 'Still untimed'
            """.trimIndent()
        assertEquals(null, LyricsfileParser.parse(untimed))

        // Truncated input after `lines:` header with unparseable timing -> null, no throw
        assertEquals(null, LyricsfileParser.parse("lines:\n  - text: 'Cutoff\n    start_ms: notanumber"))

        // Truncated after valid timed word -> still safely returns valid parsed lines without throwing
        val truncatedWithOneValid =
            """
            lines:
              - text: 'Valid'
                start_ms: 500
                words:
                  - text: 'Valid'
                    start_ms: 500
                  - text: 'broken
            """.trimIndent()
        val partial = LyricsfileParser.parse(truncatedWithOneValid)
        assertNotNull(partial)
        assertEquals(SyncType.WORD, partial!!.first)
        assertEquals(
            2,
            partial.second
                .single()
                .words.size,
        )
        assertEquals(
            "'broken",
            partial.second
                .single()
                .words[1]
                .text,
        )
    }

    @Test
    fun ttmlParserExtractsXBgSpansIntoBackgroundLineSeparateFromLead() {
        val ttml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body>
                <div>
                  <p begin="10.000" end="16.000" ttm:agent="v1">
                    <span begin="10.000" end="11.000">Lead </span>
                    <span begin="11.000" end="12.500">line</span>
                    <span ttm:role="x-bg">
                      <span begin="13.000" end="13.800">(ooh </span>
                      <span begin="13.800" end="15.500">yeah)</span>
                    </span>
                  </p>
                  <p begin="17.000" end="19.500">
                    Simple lead <span ttm:role="x-bg">(echo)</span>
                  </p>
                </div>
              </body>
            </tt>
            """.trimIndent()

        val (syncType, lines) = TtmlParser.parse(ttml)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(2, lines.size)

        val first = lines[0]
        assertEquals("Lead line", first.text)
        assertFalse(first.isBackground)
        assertEquals(listOf("Lead", "line"), first.words.map { it.text })
        val bg = first.background
        assertNotNull(bg)
        val firstBg = bg!!
        assertEquals("(ooh yeah)", firstBg.text)
        assertTrue(firstBg.isBackground)
        assertEquals(13_000L, firstBg.startMs)
        assertEquals(15_500L, firstBg.endMs)
        assertEquals(listOf("(ooh", "yeah)"), firstBg.words.map { it.text })
        assertEquals(null, firstBg.background)

        val second = lines[1]
        assertEquals("Simple lead", second.text)
        assertNotNull(second.background)
        val secondBg = second.background!!
        assertEquals("(echo)", secondBg.text)
        assertEquals(17_000L, secondBg.startMs)
        assertEquals(19_500L, secondBg.endMs)
        assertEquals(null, secondBg.background)
    }

    @Test
    fun lrcParserAttachesMergesAndDropsLeadingBackgroundRows() {
        val lrc =
            """
            [ti:BetterLyrics LRC]
            [offset:100]
            [bg:<00:05.00>(orphan dropped)]
            [00:10.00]<00:10.00>I <00:10.40>wait
            [bg:<00:11.00>(ooh)]
            [bg:<00:12.00>(yeah)]
            [00:15.00]Second line
            [bg:(softly)]
            """.trimIndent()

        val (syncType, lines) = LrcParser.parse(lrc)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(2, lines.size)

        val first = lines[0]
        assertEquals("I wait", first.text)
        val mergedBgNullable = first.background
        assertNotNull(mergedBgNullable)
        val mergedBg = mergedBgNullable!!
        assertEquals("(ooh) (yeah)", mergedBg.text)
        assertTrue(mergedBg.isBackground)
        assertEquals(11_100L, mergedBg.startMs)
        assertEquals(listOf("(ooh)", "(yeah)"), mergedBg.words.map { it.text })
        assertEquals(null, mergedBg.background)

        val second = lines[1]
        assertEquals("Second line", second.text)
        assertNotNull(second.background)
        val secondLrcBg = second.background!!
        assertEquals("(softly)", secondLrcBg.text)
        assertEquals(15_100L, secondLrcBg.startMs)
    }

    @Test
    fun lyricsPlusParserSplitsBackgroundSyllablesIntoAttachedBackground() {
        val payload =
            JSONObject().apply {
                put(
                    "lyrics",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("time", 1000)
                                put("duration", 3000)
                                put(
                                    "syllabus",
                                    JSONArray().apply {
                                        put(JSONObject().put("text", "Main ").put("time", 1000).put("duration", 500))
                                        put(JSONObject().put("text", "line").put("time", 1500).put("duration", 500))
                                        put(
                                            JSONObject()
                                                .put("text", "(back ")
                                                .put("time", 2100)
                                                .put("duration", 400)
                                                .put("isBackground", true),
                                        )
                                        put(
                                            JSONObject()
                                                .put("text", "vocal)")
                                                .put("time", 2500)
                                                .put("duration", 600)
                                                .put("role", "x-bg"),
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            }

        val (syncType, lines) = LyricsPlusParser.parse(payload)
        assertEquals(SyncType.WORD, syncType)
        assertEquals(1, lines.size)
        val lead = lines.single()
        assertEquals("Main line", lead.text)
        assertFalse(lead.isBackground)
        assertEquals(listOf("Main", "line"), lead.words.map { it.text })
        val bg = lead.background
        assertNotNull(bg)
        assertEquals("(back vocal)", bg!!.text)
        assertEquals(2100L, bg.startMs)
        assertEquals(3100L, bg.endMs)
        assertEquals(listOf("(back", "vocal)"), bg.words.map { it.text })
        assertEquals(null, bg.background)
    }

    @Test
    fun backgroundSplitterHandlesWordBoundaryLineSyncFullWidthAndEdgeCases() {
        // 1) Word-synced split at word boundary preserves timings and outer parens
        val wordLine =
            LyricLine(
                text = "Foolishly patient (Foolishly patient)",
                startMs = 10_000L,
                endMs = 15_000L,
                words =
                    listOf(
                        LyricWord("Foolishly", 10_000L, 11_000L),
                        LyricWord("patient", 11_000L, 12_000L),
                        LyricWord("(Foolishly", 12_500L, 13_800L),
                        LyricWord("patient)", 13_800L, 15_000L),
                    ),
            )
        val splitWord = LyricsBackgroundSplitter.splitLine(wordLine)
        assertEquals("Foolishly patient", splitWord.text)
        assertEquals(listOf("Foolishly", "patient"), splitWord.words.map { it.text })
        assertNotNull(splitWord.background)
        val bgWord = splitWord.background!!
        assertEquals("(Foolishly patient)", bgWord.text)
        assertEquals(12_500L, bgWord.startMs)
        assertEquals(15_000L, bgWord.endMs)
        assertEquals(listOf("(Foolishly", "patient)"), bgWord.words.map { it.text })

        // 2) Line-synced line (both empty words and untimed words) shares lead timestamps
        val lineSynced =
            LyricLine(
                text = "Keep waiting (echo)",
                startMs = 20_000L,
                endMs = 23_000L,
                words = listOf(LyricWord("Keep"), LyricWord("waiting"), LyricWord("(echo)")),
            )
        val splitLineSynced = LyricsBackgroundSplitter.splitLine(lineSynced)
        assertEquals("Keep waiting", splitLineSynced.text)
        assertNotNull(splitLineSynced.background)
        val bgLineSynced = splitLineSynced.background!!
        assertEquals("(echo)", bgLineSynced.text)
        assertEquals(20_000L, bgLineSynced.startMs)
        assertEquals(23_000L, bgLineSynced.endMs)

        // 3) Full-width brackets
        val fullWidth = LyricLine(text = "Hello （おー）", startMs = 1_000L, endMs = 2_000L)
        val splitFw = LyricsBackgroundSplitter.splitLine(fullWidth)
        assertEquals("Hello", splitFw.text)
        assertEquals("（おー）", splitFw.background!!.text)

        // 4) Edge cases that must remain untouched
        val midWord = LyricLine(text = "Still wait(ing)", startMs = 1_000L, endMs = 2_000L)
        assertEquals(midWord, LyricsBackgroundSplitter.splitLine(midWord))

        val confusingNested = LyricLine(text = "Lead (outer (inner)", startMs = 1_000L, endMs = 2_000L)
        assertEquals(confusingNested, LyricsBackgroundSplitter.splitLine(confusingNested))

        val extraClosing = LyricLine(text = "Lead (ok))", startMs = 1_000L, endMs = 2_000L)
        assertEquals(extraClosing, LyricsBackgroundSplitter.splitLine(extraClosing))

        val punctuationOnly = LyricLine(text = "Lead (...)", startMs = 1_000L, endMs = 2_000L)
        assertEquals(punctuationOnly, LyricsBackgroundSplitter.splitLine(punctuationOnly))

        val wholeBracket = LyricLine(text = "(All backing)", startMs = 1_000L, endMs = 2_000L)
        assertEquals(wholeBracket, LyricsBackgroundSplitter.splitLine(wholeBracket))

        val alreadyHasBg =
            LyricLine(
                text = "Lead (more)",
                startMs = 1_000L,
                endMs = 2_000L,
                background = LyricLine(text = "(existing)", isBackground = true),
            )
        assertEquals(alreadyHasBg, LyricsBackgroundSplitter.splitLine(alreadyHasBg))

        // Word-synced non-boundary bracket (`word(back)` joined inside one LyricWord) leaves line untouched
        val badWordBoundary =
            LyricLine(
                text = "Lead word(back)",
                startMs = 1_000L,
                endMs = 3_000L,
                words = listOf(LyricWord("Lead", 1_000L, 1_500L), LyricWord("word(back)", 1_500L, 3_000L)),
            )
        assertEquals(badWordBoundary, LyricsBackgroundSplitter.splitLine(badWordBoundary))
    }

    @Test
    fun ttmlParserPreservesSeparateAgentIdOnNestedXBgSpan() {
        val ttml =
            """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <head>
                    <metadata>
                        <ttm:agent xml:id="v1" type="person"/>
                        <ttm:agent xml:id="v2" type="person"/>
                    </metadata>
                </head>
                <body>
                    <div>
                        <p begin="00:01.000" end="00:04.000" ttm:agent="v1">
                            <span begin="00:01.000" end="00:02.500">First singer</span>
                            <span ttm:role="x-bg" ttm:agent="v2" begin="00:02.600" end="00:04.000">(Second answers)</span>
                        </p>
                        <p begin="00:04.500" end="00:07.000" ttm:agent="v2">
                            <span begin="00:04.500" end="00:07.000">Second singer lead</span>
                        </p>
                    </div>
                </body>
            </tt>
            """.trimIndent()

        val (_, lines) = TtmlParser.parse(ttml)
        assertEquals(2, lines.size)
        assertEquals(0, lines[0].singer)
        assertEquals(1, lines[0].background?.singer)
        assertEquals(1, lines[1].singer)
    }
}
