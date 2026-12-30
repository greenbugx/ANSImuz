package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistRef
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
