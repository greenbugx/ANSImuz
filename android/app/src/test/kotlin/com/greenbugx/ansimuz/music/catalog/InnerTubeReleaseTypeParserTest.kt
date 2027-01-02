package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.SearchResultRanker
import com.greenbugx.ansimuz.music.TrackPlayability
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistItem
import com.metrolist.innertubex.pages.ArtistRef
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class InnerTubeReleaseTypeParserTest {
    @Test
    fun extractsReleaseTypesAcrossTwoRowResponsiveListAndCardShelf() {
        val raw =
            """
            {
              "contents": {
                "items": [
                  {
                    "musicTwoRowItemRenderer": {
                      "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_two_ep" } },
                      "subtitle": { "runs": [ { "text": "EP" }, { "text": " • " }, { "text": "Artist A" } ] }
                    }
                  },
                  {
                    "musicResponsiveListItemRenderer": {
                      "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_resp_single" } },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Greatest Album" } ] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Single • Artist B • 2025" } ] } } }
                      ]
                    }
                  },
                  {
                    "musicCardShelfRenderer": {
                      "onTap": { "browseEndpoint": { "browseId": "MPREb_card_album" } },
                      "subtitle": { "runs": [ { "text": "Album" }, { "text": " • " }, { "text": "Artist C" } ] }
                    }
                  }
                ]
              }
            }
            """.trimIndent()
        val parsed =
            InnerTubeReleaseTypeParser.extractAlbumReleaseTypes(
                Json.parseToJsonElement(raw).jsonObject,
            )
        assertEquals(
            mapOf(
                "MPREb_two_ep" to "EP",
                "MPREb_resp_single" to "SINGLE",
                "MPREb_card_album" to "ALBUM",
            ),
            parsed,
        )
    }

    @Test
    fun selectBestMatchRejectsSinglesPrefersSameTypeAndHandlesSplitArtists() {
        val monoEp =
            MonochromeAlbum(
                monochromeId = "x:ep1",
                title = "Sad Songs",
                artistNames = listOf("Artist A", "Artist B"),
                artworkUrl = null,
                trackCount = 5,
                releaseDate = null,
                releaseType = "EP",
            )
        val candidates =
            listOf(
                AlbumItem(
                    id = "MPREb_single_same",
                    title = "Sad Songs",
                    thumbnail = "",
                    artists = listOf(ArtistRef("Artist A", "UC1")),
                ),
                AlbumItem(
                    id = "MPREb_album_same",
                    title = "Sad Songs",
                    thumbnail = "",
                    artists = listOf(ArtistRef("Artist A & Artist B", "UC1")),
                ),
                AlbumItem(
                    id = "MPREb_ep_same",
                    title = "Sad Songs",
                    thumbnail = "",
                    artists = listOf(ArtistRef("Artist A & Artist B", "UC1")),
                ),
            )
        val types =
            mapOf(
                "MPREb_single_same" to "SINGLE",
                "MPREb_album_same" to "ALBUM",
                "MPREb_ep_same" to "EP",
            )
        val picked = InnerTubeReleaseTypeParser.selectBestMatch(monoEp, candidates, types)
        assertEquals("MPREb_ep_same", picked?.id)

        val singleOnly = InnerTubeReleaseTypeParser.selectBestMatch(monoEp, listOf(candidates.first()), types)
        assertNull(singleOnly)
    }

    @Test
    fun parsesFullAlbumSearchPageMetadataWithExplicitAndArtistChips() {
        val searchPayload =
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "navigationEndpoint": {
                                          "browseEndpoint": { "browseId": "MPREb_single1" }
                                        },
                                        "flexColumns": [
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": { "runs": [ { "text": "Track One" } ] }
                                            }
                                          },
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {
                                                "runs": [
                                                  { "text": "Single" },
                                                  { "text": " • " },
                                                  { "text": "Artist S" },
                                                  { "text": " • " },
                                                  { "text": "2024" }
                                                ]
                                              }
                                            }
                                          }
                                        ]
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "navigationEndpoint": {
                                          "browseEndpoint": { "browseId": "MPREb_ep1" }
                                        },
                                        "flexColumns": [
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": { "runs": [ { "text": "Late EP" } ] }
                                            }
                                          },
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {
                                                "runs": [
                                                  { "text": "EP" },
                                                  { "text": " • " },
                                                  {
                                                    "text": "Artist E",
                                                    "navigationEndpoint": {
                                                      "browseEndpoint": { "browseId": "UC_artist_e" }
                                                    }
                                                  },
                                                  { "text": " • " },
                                                  { "text": "2023" }
                                                ]
                                              }
                                            }
                                          }
                                        ],
                                        "thumbnail": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [
                                                { "url": "https://cdn.example/ep1.jpg", "width": 544 }
                                              ]
                                            }
                                          }
                                        },
                                        "badges": [
                                          {
                                            "musicInlineBadgeRenderer": {
                                              "icon": { "iconType": "MUSIC_EXPLICIT_BADGE" }
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        val parsedSearch =
            InnerTubeReleaseTypeParser.parseAlbumSearchPage(
                Json.parseToJsonElement(searchPayload).jsonObject,
            )
        assertEquals(2, parsedSearch.items.size)
        assertEquals("SINGLE", parsedSearch.releaseTypes["MPREb_single1"])
        assertEquals("EP", parsedSearch.releaseTypes["MPREb_ep1"])
        assertTrue(parsedSearch.items[1].explicit)
        assertEquals(2023, parsedSearch.items[1].year)
        val firstArtist = parsedSearch.items[1].artists.first()
        assertEquals("UC_artist_e", firstArtist.id)
    }

    @Test
    fun extractsBrowseAndSearchTypesThroughInnerTubeCatalogWithMockEngine() =
        runBlocking {
            val searchPayload = sampleSearchJson()
            val homePayload = sampleHomeJson()

            val mockEngine =
                MockEngine { request ->
                    val path = request.url.encodedPath
                    val json =
                        when {
                            path.endsWith("/youtubei/v1/search") -> searchPayload
                            path.endsWith("/youtubei/v1/browse") -> homePayload
                            else -> """{}"""
                        }
                    respond(
                        content = json,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val http = BackendHttp(clientOverride = HttpClient(mockEngine))
            val catalog = InnerTubeCatalog(http)

            val searchAlbums = catalog.searchAlbums("late", 10)
            assertEquals(listOf("MPREb_single1", "MPREb_ep1"), searchAlbums.map { it.albumId })
            assertEquals(listOf("SINGLE", "EP"), searchAlbums.map { it.releaseType })

            val homeJson = catalog.homeJson(10)
            val sections = JSONObject(homeJson).getJSONArray("sections")
            assertEquals(1, sections.length())
            val firstSection = sections.getJSONObject(0)
            val items = firstSection.getJSONArray("items")
            assertEquals(1, items.length())
            assertEquals("MPREb_home_ep", items.getJSONObject(0).getString("id"))
            assertEquals("EP", items.getJSONObject(0).getString("releaseType"))
        }

    @Test
    fun extractsGzippedBrowseReleaseTypesAndSplitsArtistEpsAboveAlbums() =
        runBlocking {
            val artistPayload = sampleArtistJson()
            val gzipped = gzip(artistPayload)

            val mockEngine =
                MockEngine { request ->
                    val path = request.url.encodedPath
                    if (path.endsWith("/youtubei/v1/browse")) {
                        respond(
                            content = gzipped,
                            status = HttpStatusCode.OK,
                            headers =
                                headersOf(
                                    HttpHeaders.ContentType to listOf("application/json"),
                                    HttpHeaders.ContentEncoding to listOf("gzip"),
                                ),
                        )
                    } else {
                        respond("{}", HttpStatusCode.OK)
                    }
                }
            val http = BackendHttp(clientOverride = HttpClient(mockEngine))
            val catalog = InnerTubeCatalog(http)

            val parsed = JSONObject(catalog.artistJson("UC_artist_test")).getJSONObject("artist")
            val eps = parsed.getJSONArray("eps")
            val albums = parsed.getJSONArray("albums")
            val singles = parsed.getJSONArray("singles")

            assertEquals(1, eps.length())
            assertEquals("MPREb_artist_ep", eps.getJSONObject(0).getString("albumId"))
            assertEquals("EP", eps.getJSONObject(0).getString("type"))

            assertEquals(1, albums.length())
            assertEquals("MPREb_artist_album", albums.getJSONObject(0).getString("albumId"))
            assertEquals("MPAD_albums", parsed.getString("albumsBrowseId"))
            assertEquals("pAlb", parsed.getString("albumsParams"))

            assertEquals(1, singles.length())
            assertEquals("MPREb_artist_single", singles.getJSONObject(0).getString("albumId"))
            assertEquals("Single", singles.getJSONObject(0).getString("type"))
            assertEquals("MPAD_singles", parsed.getString("singlesBrowseId"))
            assertEquals("pSing", parsed.getString("singlesParams"))
        }

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    private fun sampleArtistJson(): String =
        """
        {
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": { "runs": [ { "text": "Artist Test" } ] }
            }
          },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": {
                                    "runs": [
                                      {
                                        "text": "Albums",
                                        "navigationEndpoint": {
                                          "browseEndpoint": { "browseId": "MPAD_albums", "params": "pAlb" }
                                        }
                                      }
                                    ]
                                  }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [ { "text": "Main Album" } ] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_artist_album" }
                                    },
                                    "subtitle": { "runs": [ { "text": "2024" } ] }
                                  }
                                }
                              ]
                            }
                          },
                          {
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": {
                                    "runs": [
                                      {
                                        "text": "Singles and EPs",
                                        "navigationEndpoint": {
                                          "browseEndpoint": { "browseId": "MPAD_singles", "params": "pSing" }
                                        }
                                      }
                                    ]
                                  }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [ { "text": "Hit Single" } ] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_artist_single" }
                                    },
                                    "subtitle": {
                                      "runs": [ { "text": "Single" }, { "text": " • " }, { "text": "2025" } ]
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [ { "text": "Mini EP" } ] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_artist_ep" }
                                    },
                                    "subtitle": {
                                      "runs": [ { "text": "EP" }, { "text": " • " }, { "text": "2024" } ]
                                    }
                                  }
                                }
                              ]
                            }
                          }
                        ]
                      }
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

    private fun sampleSearchJson(): String =
        """
        {
          "contents": {
            "musicShelfRenderer": {
              "contents": [
                {
                  "musicResponsiveListItemRenderer": {
                    "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_single1" } },
                    "flexColumns": [
                      {
                        "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [ { "text": "Track One" } ] }
                        }
                      },
                      {
                        "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [ { "text": "Single • Artist S • 2024" } ] }
                        }
                      }
                    ]
                  }
                },
                {
                  "musicResponsiveListItemRenderer": {
                    "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_ep1" } },
                    "flexColumns": [
                      {
                        "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [ { "text": "Late EP" } ] }
                        }
                      },
                      {
                        "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [ { "text": "EP • Artist E • 2023" } ] }
                        }
                      }
                    ]
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

    private fun sampleHomeJson(): String =
        """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [ { "text": "Albums & singles" } ] }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [ { "text": "Skip Me" } ] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_home_single" }
                                    },
                                    "subtitle": {
                                      "runs": [
                                        { "text": "Single" },
                                        { "text": " • " },
                                        { "text": "Artist H" }
                                      ]
                                    },
                                    "thumbnailRenderer": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": {
                                          "thumbnails": [
                                            { "url": "https://cdn.example/s.jpg", "width": 226 }
                                          ]
                                        }
                                      }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [ { "text": "Keep EP" } ] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_home_ep" }
                                    },
                                    "subtitle": {
                                      "runs": [
                                        { "text": "EP" },
                                        { "text": " • " },
                                        { "text": "Artist H" }
                                      ]
                                    },
                                    "thumbnailRenderer": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": {
                                          "thumbnails": [
                                            { "url": "https://cdn.example/e.jpg", "width": 226 }
                                          ]
                                        }
                                      }
                                    }
                                  }
                                }
                              ]
                            }
                          }
                        ]
                      }
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

    @Test
    fun innerTubeSearchSupportFormatsArtistsDropsSinglesAndRanksAlbums() {
        assertEquals(
            "9.85 crore monthly listeners",
            InnerTubeSearchSupport.formatArtistDescription("Artist • 9.85\u00A0crore monthly audience"),
        )
        assertEquals(
            "6.72K subscribers",
            InnerTubeSearchSupport.formatArtistDescription("Artist • 6.72K subscribers"),
        )

        val cached = mutableListOf<Triple<String, String, String?>>()
        val artists =
            InnerTubeSearchSupport.buildArtistResultsJson(
                artists =
                    listOf(
                        ArtistItem(
                            "UC_sza",
                            "SZA",
                            "https://cdn.example/sza.jpg",
                            "Artist • 9.85 crore monthly audience",
                        ),
                        ArtistItem(
                            "UC_other",
                            "Doja Cat",
                            "https://cdn.example/doja.jpg",
                            "Artist • 24 crore monthly audience",
                        ),
                    ),
                query = "SZA",
            ) { name, id, art -> cached.add(Triple(name, id, art)) }
        assertEquals(1, artists.size)
        assertEquals("UC_sza", artists[0].getString("artistId"))
        assertEquals("9.85 crore monthly listeners", artists[0].getString("description"))
        assertEquals(1, cached.size)

        val albums =
            InnerTubeSearchSupport.buildAlbumResultsJson(
                items =
                    listOf(
                        AlbumItem("MPREb_single", "Solo Single", "", listOf(ArtistRef("SZA", "UC_sza")), 2025),
                        AlbumItem("MPREb_ep", "Saturn", "", listOf(ArtistRef("SZA", "UC_sza")), 2024),
                        AlbumItem("MPREb_alb", "SOS", "", listOf(ArtistRef("SZA", "UC_sza")), 2022),
                    ),
                releaseTypes = mapOf("MPREb_single" to "SINGLE", "MPREb_ep" to "EP", "MPREb_alb" to "ALBUM"),
                query = "Saturn",
            )
        assertEquals(listOf("MPREb_ep", "MPREb_alb"), albums.map { it.getString("albumId") })
        assertEquals("EP", albums[0].getString("releaseType"))
        assertEquals("Album", albums[1].getString("releaseType"))
    }

    @Test
    fun parseArtistSearchPageFiltersUnverifiedUserChannelsFansAndGimmicks() {
        val parsed =
            InnerTubeSearchSupport.parseArtistSearchPage(
                Json.parseToJsonElement(mixedArtistSearchJson()).jsonObject,
            )
        assertEquals(6, parsed.size)

        // Official artist with monthly audience passes; fan/tribute accounts are dropped.
        val vkieVerified =
            InnerTubeSearchSupport.buildVerifiedArtistResultsJson(parsed, "vkie") { _, _, _ -> }
        assertEquals(listOf("UC_vkie_oac"), vkieVerified.map { it.getString("artistId") })
        assertEquals("84.4K monthly listeners", vkieVerified[0].getString("description"))

        // User-channel profile is strictly rejected even with 3.01 crore subscribers.
        val trapRejected =
            InnerTubeSearchSupport.buildVerifiedArtistResultsJson(parsed, "Trap Nation") { _, _, _ -> }
        assertTrue(trapRejected.isEmpty())

        // Impersonator channel with 313 subscribers and no monthly listeners is rejected with zero fallback.
        val fakeD4vdRejected =
            InnerTubeSearchSupport.buildVerifiedArtistResultsJson(parsed, "d4vd") { _, _, _ -> }
        assertTrue(fakeD4vdRejected.isEmpty())

        // Exact-name legacy official artist >= 100K subscribers passes.
        val lataLegacy =
            InnerTubeSearchSupport.buildVerifiedArtistResultsJson(parsed, "Lata Mangeshkar") { _, _, _ -> }
        assertEquals(listOf("UC_lata_legacy"), lataLegacy.map { it.getString("artistId") })

        // Partial query also preserves >= 100K legacy official artist without dropping partial matches.
        val lataPartial =
            InnerTubeSearchSupport.buildVerifiedArtistResultsJson(parsed, "Lata") { _, _, _ -> }
        assertEquals(listOf("UC_lata_legacy"), lataPartial.map { it.getString("artistId") })
    }

    @Test
    fun searchArtistsMergesSuggestionsForPartialQueriesWithoutFakeAccounts() =
        runBlocking {
            val mockEngine =
                MockEngine { request ->
                    val path = request.url.encodedPath
                    val responseBody =
                        when {
                            path.endsWith("/youtubei/v1/music/get_search_suggestions") ->
                                """
                                {
                                  "contents": [{
                                    "searchSuggestionsSectionRenderer": {
                                      "contents": [
                                        ${
                                    artistRowJson(
                                        browseId = "UCL0-89BZ7NWvJfmwDunDJ-A",
                                        name = "Seedhe Maut",
                                        pageType = "MUSIC_PAGE_TYPE_ARTIST",
                                        subtitle = "11.8M monthly audience",
                                    )
                                }
                                      ]
                                    }
                                  }]
                                }
                                """.trimIndent()
                            path.endsWith("/youtubei/v1/search") ->
                                artistShelfWrapperJson(
                                    listOf(
                                        artistRowJson(
                                            browseId = "UC_bad_seed",
                                            name = "Bad Seed",
                                            pageType = "MUSIC_PAGE_TYPE_ARTIST",
                                            subtitle = "Artist • 63 subscribers",
                                        ),
                                        artistRowJson(
                                            browseId = "UC_seedhe_melghat",
                                            name = "Seedhe Melghat Se",
                                            pageType = "MUSIC_PAGE_TYPE_ARTIST",
                                            subtitle = "Artist • 15 subscribers",
                                        ),
                                    ).joinToString(","),
                                )
                            else -> "{}"
                        }
                    respond(
                        content = responseBody,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val catalog = InnerTubeCatalog(BackendHttp(clientOverride = HttpClient(mockEngine)))
            val seedResult = JSONObject(catalog.searchArtistsJson("Seed", 8)).getJSONArray("artists")
            assertEquals(1, seedResult.length())
            assertEquals("UCL0-89BZ7NWvJfmwDunDJ-A", seedResult.getJSONObject(0).getString("id"))
            assertEquals("Seedhe Maut", seedResult.getJSONObject(0).getString("displayName"))
        }

    @Test
    fun buildVerifiedArtistResultsSupportsTypoStylizedPartialAndLegacySubtitles() {
        val mixedCandidates =
            listOf(
                VerifiedArtistCandidate(
                    id = "UC_arijit_oac",
                    name = "Arijit Singh",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 726M monthly audience",
                ),
                VerifiedArtistCandidate(
                    id = "UC_arijit_dup",
                    name = "Arijit Singh",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 53K subscribers",
                ),
                VerifiedArtistCandidate(
                    id = "UC_arjit_fan",
                    name = "Arjit Singh Ka Fan",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 24 subscribers",
                ),
                VerifiedArtistCandidate(
                    id = "UC_krsna_oac",
                    name = "KR\$NA",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 244M monthly audience",
                ),
                VerifiedArtistCandidate(
                    id = "UC_lata_blank_search",
                    name = "Lata Bare",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "",
                    fromSuggestionEntity = false,
                ),
                VerifiedArtistCandidate(
                    id = "UC_lata_blank_sugg",
                    name = "Lata Mangeshkar",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "",
                    fromSuggestionEntity = true,
                ),
            )
        val arjitIds =
            InnerTubeSearchSupport
                .buildVerifiedArtistResultsJson(mixedCandidates, "Arjit") { _, _, _ -> }
                .map { it.getString("artistId") }
        assertEquals(listOf("UC_arijit_oac"), arjitIds)

        val krsnaIds =
            InnerTubeSearchSupport
                .buildVerifiedArtistResultsJson(mixedCandidates, "Krsna") { _, _, _ -> }
                .map { it.getString("artistId") }
        assertEquals(listOf("UC_krsna_oac"), krsnaIds)

        val lataBlankIds =
            InnerTubeSearchSupport
                .buildVerifiedArtistResultsJson(mixedCandidates, "Lat") { _, _, _ -> }
                .map { it.getString("artistId") }
        assertEquals(listOf("UC_lata_blank_sugg"), lataBlankIds)
    }

    private fun artistShelfWrapperJson(rowsJson: String): String =
        """
        {
          "contents": {
            "tabbedSearchResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{ "musicShelfRenderer": { "contents": [$rowsJson] } }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

    private fun mixedArtistSearchJson(): String {
        val rows =
            listOf(
                artistRowJson(
                    browseId = "UC_vkie_oac",
                    name = "vkie",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 84.4K monthly audience",
                ),
                artistRowJson(
                    browseId = "UC_vkie_fan",
                    name = "vkie fan",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 189 subscribers",
                ),
                artistRowJson(
                    browseId = "UC_trap_user",
                    name = "Trap Nation",
                    pageType = "MUSIC_PAGE_TYPE_USER_CHANNEL",
                    subtitle = "Profile • 3.01 crore subscribers",
                ),
                artistRowJson(
                    browseId = "UC_fake_d4vd",
                    name = "d4vd",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 313 subscribers",
                ),
                artistRowJson(
                    browseId = "UC_lata_legacy",
                    name = "Lata Mangeshkar",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 12.9 lakh subscribers",
                ),
                artistRowJson(
                    browseId = "UC_tribute_monthly",
                    name = "vkie Tribute",
                    pageType = "MUSIC_PAGE_TYPE_ARTIST",
                    subtitle = "Artist • 50K monthly audience",
                ),
            ).joinToString(",")
        return """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [$rows]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
    }

    private fun artistRowJson(
        browseId: String,
        name: String,
        pageType: String,
        subtitle: String,
    ): String =
        """
        {
          "musicResponsiveListItemRenderer": {
            "navigationEndpoint": {
              "browseEndpoint": {
                "browseId": "$browseId",
                "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "$pageType" }
                }
              }
            },
            "flexColumns": [
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "$name" } ] } } },
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "$subtitle" } ] } } }
            ]
          }
        }
        """.trimIndent()

    @Test
    fun searchResultRankerOrdersArtistSongsAndExactAlbumsAcrossQueries() {
        val szaArtist = MusicSearchArtist("UC_sza", "SZA", "9.85 crore monthly listeners")
        val weekndArtist = MusicSearchArtist("UC_wknd", "The Weeknd", "11 crore monthly listeners")
        val snooze = playableSong("v_snooze", "Snooze", listOf("SZA"), "SOS")
        val saturnSong = playableSong("v_saturn", "Saturn", listOf("SZA"), "Saturn")
        val killBill = playableSong("v_kb", "Kill Bill", listOf("SZA"), "SOS")
        val callOut = playableSong("v_con", "Call Out My Name", listOf("The Weeknd"), "My Dear Melancholy,")
        val sosAlbum = MusicSearchAlbum("MPREb_sos", "SOS", "Album", listOf("SZA"), "2022")
        val ctrlAlbum = MusicSearchAlbum("MPREb_ctrl", "Ctrl", "Album", listOf("SZA"), "2017")
        val saturnEp = MusicSearchAlbum("MPREb_saturn", "Saturn", "EP", listOf("SZA"), "2024")
        val mdmEp = MusicSearchAlbum("MPREb_mdm", "My Dear Melancholy,", "EP", listOf("The Weeknd"), "2018")

        // Artist query: Artist -> Songs -> Albums/EPs.
        val szaRanked =
            SearchResultRanker.rankMixedItems(
                query = "SZA",
                songs = listOf(snooze, killBill),
                artists = listOf(szaArtist),
                albums = listOf(sosAlbum, ctrlAlbum),
            )
        assertEquals(
            listOf(
                "artist:UC_sza",
                "song:ytmusic:v_snooze:SZA",
                "song:ytmusic:v_kb:SZA",
                "album:MPREb_sos",
                "album:MPREb_ctrl",
            ),
            szaRanked.map { it.stableKey },
        )

        // Album + Artist query: Matching album ranks #1 before songs and artist.
        val sosSzaRanked =
            SearchResultRanker.rankMixedItems(
                query = "SOS SZA",
                songs = listOf(killBill, snooze),
                artists = listOf(szaArtist),
                albums = listOf(ctrlAlbum, sosAlbum),
            )
        assertEquals("album:MPREb_sos", sosSzaRanked.first().stableKey)

        val ctrlSzaRanked =
            SearchResultRanker.rankMixedItems(
                query = "Ctrl SZA",
                songs = listOf(killBill, snooze),
                artists = listOf(szaArtist),
                albums = listOf(sosAlbum, ctrlAlbum),
            )
        assertEquals("album:MPREb_ctrl", ctrlSzaRanked.first().stableKey)

        // Exact EP title & EP + Artist queries place EP at #1.
        val mdmExactRanked =
            SearchResultRanker.rankMixedItems(
                query = "My Dear Melancholy",
                songs = listOf(callOut),
                artists = listOf(weekndArtist),
                albums = listOf(mdmEp),
            )
        assertEquals("album:MPREb_mdm", mdmExactRanked.first().stableKey)

        val mdmArtistRanked =
            SearchResultRanker.rankMixedItems(
                query = "My Dear Melancholy The Weeknd",
                songs = listOf(callOut),
                artists = listOf(weekndArtist),
                albums = listOf(mdmEp),
            )
        assertEquals("album:MPREb_mdm", mdmArtistRanked.first().stableKey)

        // Shared song + EP title places song first and EP right after.
        val saturnRanked =
            SearchResultRanker.rankMixedItems(
                query = "Saturn",
                songs = listOf(saturnSong, killBill),
                artists = emptyList(),
                albums = listOf(saturnEp, sosAlbum),
            )
        assertEquals("song:ytmusic:v_saturn:SZA", saturnRanked[0].stableKey)
        assertEquals("album:MPREb_saturn", saturnRanked[1].stableKey)

        // Non-ASCII diacritics fold cleanly and buildUnifiedSearchPayload emits mixed JSON "items".
        val (_, unifiedItems) =
            InnerTubeSearchSupport.buildUnifiedSearchPayload(
                query = "juz pozno vkie",
                songResults =
                    listOf(
                        songJson("v_other", "Other", listOf("vkie")),
                        songJson("v_juz", "JUŻ PÓŹNO", listOf("vkie")),
                    ),
                artistResults = emptyList(),
                albumResults = emptyList(),
                limit = 2,
            )
        assertFalse(unifiedItems.isEmpty())
        assertEquals("song", unifiedItems[0].getString("kind"))
        assertEquals("v_juz", unifiedItems[0].getString("providerId"))
    }

    private fun playableSong(
        id: String,
        title: String,
        artists: List<String>,
        album: String? = null,
    ): MusicSearchResult =
        MusicSearchResult(
            providerId = id,
            provider = MusicProvider.YOUTUBE_MUSIC,
            title = title,
            artists = artists,
            album = album,
            sourceUrl = "https://www.youtube.com/watch?v=$id",
            playability = TrackPlayability.PLAYABLE,
        )

    @Test
    fun artistJsonExpandsTopTracksViaSongsMoreEndpointUpToTwentyTracks() =
        runBlocking {
            val inlineItems =
                (1..5).joinToString(",") { i ->
                    responsiveSongItemJson("v_inline_$i", "Inline $i", "Artist Test")
                }
            val expandedItems =
                (1..22).joinToString(",") { i ->
                    val id = if (i <= 3) "v_inline_$i" else "v_more_$i"
                    val videoType = if (i == 6) "MUSIC_VIDEO_TYPE_OMV" else "MUSIC_VIDEO_TYPE_ATV"
                    responsiveSongItemJson(id, "Track $i", "Artist Test", videoType = videoType)
                }
            val artistRoot = artistSongsTestPayload(inlineItems, songsBrowseId = "VL_artist_songs")
            val playlistRoot = playlistSongsTestPayload(expandedItems)

            val mockEngine =
                MockEngine { request ->
                    val bodyText =
                        when (val content = request.body) {
                            is TextContent -> content.text
                            is OutgoingContent.ByteArrayContent -> content.bytes().decodeToString()
                            else -> ""
                        }
                    val responseBody =
                        if ("VL_artist_songs" in bodyText) {
                            playlistRoot
                        } else {
                            artistRoot
                        }
                    respond(
                        content = responseBody,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val catalog = InnerTubeCatalog(BackendHttp(clientOverride = HttpClient(mockEngine)))
            val parsed = JSONObject(catalog.artistJson("UC_expand_artist")).getJSONObject("artist")
            val topTracks = parsed.getJSONArray("topTracks")
            assertEquals(20, topTracks.length())
            val ids = (0 until topTracks.length()).map { topTracks.getJSONObject(it).getString("providerId") }
            assertEquals("v_inline_1", ids.first())
            assertFalse("v_more_6" in ids)
            assertEquals(ids.size, ids.toSet().size)
        }

    private fun responsiveSongItemJson(
        videoId: String,
        title: String,
        artistName: String,
        videoType: String = "MUSIC_VIDEO_TYPE_ATV",
    ): String =
        """
        {
          "musicResponsiveListItemRenderer": {
            "playlistItemData": { "videoId": "$videoId" },
            "overlay": {
              "musicItemThumbnailOverlayRenderer": {
                "content": {
                  "musicPlayButtonRenderer": {
                    "playNavigationEndpoint": {
                      "watchEndpoint": {
                        "videoId": "$videoId",
                        "watchEndpointMusicSupportedConfigs": {
                          "watchEndpointMusicConfig": { "musicVideoType": "$videoType" }
                        }
                      }
                    }
                  }
                }
              }
            },
            "flexColumns": [
              {
                "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [ { "text": "$title" } ] }
                }
              },
              {
                "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [ { "text": "$artistName" } ] }
                }
              }
            ]
          }
        }
        """.trimIndent()

    private fun artistSongsTestPayload(
        inlineItemsJson: String,
        songsBrowseId: String,
    ): String =
        """
        {
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": { "runs": [ { "text": "Artist Test" } ] }
            }
          },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicShelfRenderer": {
                              "title": { "runs": [ { "text": "Songs" } ] },
                              "contents": [$inlineItemsJson],
                              "bottomEndpoint": {
                                "browseEndpoint": { "browseId": "$songsBrowseId" }
                              }
                            }
                          }
                        ]
                      }
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

    private fun playlistSongsTestPayload(itemsJson: String): String =
        """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicPlaylistShelfRenderer": {
                              "contents": [$itemsJson]
                            }
                          }
                        ]
                      }
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

    private fun songJson(
        id: String,
        title: String,
        artists: List<String>,
    ): JSONObject =
        JSONObject().apply {
            put("providerId", id)
            put("provider", "ytmusic")
            put("title", title)
            put("artists", JSONArray(artists))
            put("sourceUrl", "https://www.youtube.com/watch?v=$id")
            put("playability", "PLAYABLE")
        }
}
