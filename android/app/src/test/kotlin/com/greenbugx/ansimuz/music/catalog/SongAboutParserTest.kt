package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.TrackPlayability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongAboutParserTest {
    @Test
    fun compactCountAndAlbumListeningSum() {
        assertEquals("950", SongAboutParser.normalizePlayCount("950"))
        assertEquals("1.2K", SongAboutParser.normalizePlayCount("1234"))
        assertEquals("12M", SongAboutParser.normalizePlayCount("12M plays"))
        assertEquals("4.5K", SongAboutParser.normalizePlayCount("4.5K views"))
        assertEquals("49M", SongAboutParser.normalizePlayCount("4.9 crore plays"))
        assertEquals("720K", SongAboutParser.normalizePlayCount("7.2 lakh plays"))
        assertEquals("950K", SongAboutParser.normalizePlayCount("9.5 lakh plays"))
        assertEquals(true, SongAboutParser.isPlayOrViewCountText("4.9 crore plays"))
        assertEquals(true, SongAboutParser.isPlayOrViewCountText("7.2 lakh views"))
        assertEquals(false, SongAboutParser.isPlayOrViewCountText("Kumar Sanu"))

        val tracks =
            listOf(
                MusicCatalogTrack(
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "vid11111111",
                    title = "One",
                    playCount = "12M",
                    playability = TrackPlayability.PLAYABLE,
                    sourceUrl = "https://www.youtube.com/watch?v=vid11111111",
                ),
                MusicCatalogTrack(
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "vid22222222",
                    title = "Two",
                    playCount = "4.5M",
                    playability = TrackPlayability.PLAYABLE,
                    sourceUrl = "https://www.youtube.com/watch?v=vid22222222",
                ),
                MusicCatalogTrack(
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "vid33333333",
                    title = "Three",
                    playCount = "800K",
                    playability = TrackPlayability.PLAYABLE,
                    sourceUrl = "https://www.youtube.com/watch?v=vid33333333",
                ),
            )
        assertEquals("17M", SongAboutParser.sumAlbumListening(tracks))
        assertNull(
            SongAboutParser.sumAlbumListening(
                listOf(
                    MusicCatalogTrack(
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        providerId = "vid44444444",
                        title = "Four",
                        playability = TrackPlayability.PLAYABLE,
                        sourceUrl = "https://www.youtube.com/watch?v=vid44444444",
                    ),
                ),
            ),
        )
    }

    @Test
    fun parseWatchHtmlExtractsViewsLikesReleaseDateAndSkipsStubObjects() {
        val html =
            """
            <html><head><script>
            var ytInitialPlayerResponse = {};
            var ytInitialPlayerResponse = {"videoDetails":{"videoId":"abcdefghijk","viewCount":"2345678","shortDescription":"Provided to YouTube\n\nReleased on: 2021-07-16 · Tips\nAuto-generated"}};
            var ytInitialData = {};
            var ytInitialData = {"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
              {"videoPrimaryInfoRenderer":{"videoActions":{"menuRenderer":{"topLevelButtons":[
                {"segmentedLikeDislikeButtonViewModel":{"likeButtonViewModel":{"likeButtonViewModel":{"toggleButtonViewModel":{"toggleButtonViewModel":{"defaultButtonViewModel":{"buttonViewModel":{"title":"45K"}}}}}}}}
              ]}}}}
            ]}}}}};
            </script></head></html>
            """.trimIndent()

        val parsed = SongAboutParser.parseWatchHtml(html, "abcdefghijk")!!
        assertEquals("2021-07-16", parsed.releaseDate)
        assertEquals("2.3M", parsed.plays)
        assertEquals("45K", parsed.likes)

        val badDate = SongAboutParser.parseWatchHtml(html.replace("2021-07-16", "2021-02-30"), "abcdefghijk")!!
        assertNull(badDate.releaseDate)

        val textDate = SongAboutParser.parseWatchHtml(html.replace("2021-07-16", "Aug 10, 2018"), "abcdefghijk")!!
        assertEquals("2018-08-10", textDate.releaseDate)
    }

    @Test
    fun parseCreditsJsonExtractsPerformedWrittenProducedOnly() {
        val json =
            """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {"dismissableDialogContentSectionRenderer":{"title":{"runs":[{"text":"Performed by"}]},"subtitle":{"runs":[{"text":"Alka Yagnik"},{"text":"\n"},{"text":"Kumar Sanu"}]}}},
                            {"dismissableDialogContentSectionRenderer":{"title":{"runs":[{"text":"Written by"}]},"subtitle":{"runs":[{"text":"Sameer"}]}}},
                            {"dismissableDialogContentSectionRenderer":{"title":{"runs":[{"text":"Produced by"}]},"subtitle":{"runs":[{"text":"Nadeem-Shravan"}]}}},
                            {"dismissableDialogContentSectionRenderer":{"title":{"runs":[{"text":"Source"}]},"subtitle":{"runs":[{"text":"Tips Music"}]}}}
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()

        val credits = SongAboutParser.parseCreditsJson(json)
        assertEquals("Alka Yagnik, Kumar Sanu", credits.performedBy)
        assertEquals("Sameer", credits.writtenBy)
        assertEquals("Nadeem-Shravan", credits.producedBy)
    }

    @Test
    fun extractAlbumAndCreditsEndpointFromNextJson() {
        val nextJson =
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "musicQueueRenderer": {
                              "content": {
                                "playlistPanelRenderer": {
                                  "contents": [{
                                    "playlistPanelVideoRenderer": {
                                      "videoId": "vid12345678",
                                      "longBylineText": {
                                        "runs": [
                                          {"text": "Arijit Singh"},
                                          {"text": " • "},
                                          {"text": "Aashiqui 2", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_12345"}}},
                                          {"text": " • "},
                                          {"text": "2013"}
                                        ]
                                      },
                                      "menu": {
                                        "menuRenderer": {
                                          "items": [{
                                            "menuNavigationItemRenderer": {
                                              "text": {"runs": [{"text": "View song credits"}]},
                                              "navigationEndpoint": {
                                                "browseEndpoint": {
                                                  "browseId": "MPTCvid12345678",
                                                  "params": "abc"
                                                }
                                              }
                                            }
                                          }]
                                        }
                                      }
                                    }
                                  }]
                                }
                              }
                            }
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
            """.trimIndent()

        val nextInfo = SongAboutParser.extractFromNextJson(nextJson, "vid12345678")
        assertEquals("Aashiqui 2", nextInfo.albumTitle)
        assertEquals("2013", nextInfo.releaseYear)
        assertEquals(
            "vid12345678",
            SongAboutParser.extractYouTubeVideoId("https://www.youtube.com/watch?v=vid12345678"),
        )

        val endpoint = SongAboutParser.findCreditsBrowseEndpoint(nextJson, "vid12345678")
        assertEquals("MPTCvid12345678", endpoint?.first)
        assertEquals("abc", endpoint?.second)
    }
}
