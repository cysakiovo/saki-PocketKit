package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonParser
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * YouTube 直播推荐 / 搜索的结构解析测试（只读合成样本，不发网络请求）。
 * 样本结构取自 /live 首页与直播筛选搜索结果（videoRenderer + continuationCommand）。
 */
class YoutubeLivePlatformTest {

    private fun obj(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun recommendKeepsOnlyLiveShelfEntries() {
        val data = obj(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "richGridRenderer": {
                          "contents": [{
                            "richSectionRenderer": {
                              "content": {
                                "richShelfRenderer": {
                                  "title": {"runs": [{"text": "Live Now"}]},
                                  "contents": [
                                    {
                                      "richItemRenderer": {
                                        "content": {
                                          "videoRenderer": {
                                            "videoId": "AAAAAAAAAAA",
                                            "title": {"runs": [{"text": "Live A"}]},
                                            "ownerText": {"runs": [{"text": "Channel A"}]},
                                            "thumbnail": {"thumbnails": [
                                              {"url": "https://i.ytimg.com/vi/AAAAAAAAAAA/hq720.jpg"}
                                            ]},
                                            "viewCountText": {"runs": [{"text": "1,234"}, {"text": " watching"}]}
                                          }
                                        }
                                      }
                                    },
                                    {
                                      "richItemRenderer": {
                                        "content": {
                                          "videoRenderer": {
                                            "videoId": "BBBBBBBBBBB",
                                            "title": {"runs": [{"text": "Upcoming"}]},
                                            "upcomingEventData": {"startTime": "1"}
                                          }
                                        }
                                      }
                                    },
                                    {
                                      "richItemRenderer": {
                                        "content": {
                                          "videoRenderer": {
                                            "videoId": "CCCCCCCCCCC",
                                            "title": {"runs": [{"text": "Recent"}]},
                                            "publishedTimeText": {"simpleText": "Streamed 2h ago"},
                                            "lengthText": {"simpleText": "1:00:00"}
                                          }
                                        }
                                      }
                                    }
                                  ]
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
            """.trimIndent()
        )
        val cards = YoutubeLivePlatform.parseRecommendCards(data)
        assertEquals(1, cards.size)
        val card = cards.single()
        assertEquals("AAAAAAAAAAA", card.roomId)
        assertEquals("Live A", card.title)
        assertEquals("Channel A", card.anchor)
        assertEquals("https://www.youtube.com/live/AAAAAAAAAAA", card.sourceUrl)
        assertNotNull(card.coverUrl)
        assertEquals(1234L, card.online)
    }

    @Test
    fun searchKeepsOnlyEntriesWithLiveNowBadge() {
        val data = obj(
            """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [{
                        "itemSectionRenderer": {
                          "contents": [
                            {
                              "videoRenderer": {
                                "videoId": "DDDDDDDDDDD",
                                "title": {"runs": [{"text": "Live Search"}]},
                                "ownerText": {"runs": [{"text": "News"}]},
                                "badges": [
                                  {"metadataBadgeRenderer": {"style": "BADGE_STYLE_TYPE_LIVE_NOW", "label": "LIVE"}}
                                ],
                                "viewCountText": {"simpleText": "1,000 watching"}
                              }
                            },
                            {
                              "videoRenderer": {
                                "videoId": "EEEEEEEEEEE",
                                "title": {"runs": [{"text": "Normal video"}]},
                                "badges": [
                                  {"metadataBadgeRenderer": {"style": "BADGE_STYLE_TYPE_SIMPLE", "label": "New"}}
                                ]
                              }
                            }
                          ]
                        }
                      }, {
                        "continuationItemRenderer": {
                          "continuationEndpoint": {
                            "continuationCommand": {"token": "TOKEN123"}
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val cards = YoutubeLivePlatform.parseSearchCards(data)
        assertEquals(1, cards.size)
        assertEquals("DDDDDDDDDDD", cards.single().roomId)
        assertEquals("TOKEN123", YoutubeLivePlatform.parseSearchToken(data))
        assertNull(YoutubeLivePlatform.parseSearchToken(obj("{}")))
    }

    @Test
    fun youtubeDeclaresDiscoverCapabilities() {
        assertTrue(
            YoutubeLivePlatform.capabilities.containsAll(
                listOf(
                    com.saki.videocut.live.LiveCapability.RECOMMEND,
                    com.saki.videocut.live.LiveCapability.SEARCH,
                    com.saki.videocut.live.LiveCapability.PLAY,
                    com.saki.videocut.live.LiveCapability.LOGIN
                )
            )
        )
    }

    @Test
    fun parsesSubscriptionPageChannelsAndNextToken() {
        val root = obj(
            """
            {
              "items": [
                {
                  "snippet": {
                    "title": "Alpha Live",
                    "resourceId": {"channelId": "UCAAAAAAAAAAAAAAAAAAAAAA"},
                    "thumbnails": {"high": {"url": "https://yt3.ggpht.com/a.jpg"}}
                  }
                },
                {
                  "snippet": {
                    "title": "Bad channel",
                    "resourceId": {"channelId": "not-a-channel"}
                  }
                },
                {
                  "snippet": {
                    "title": "Beta Live",
                    "resourceId": {"channelId": "UCBBBBBBBBBBBBBBBBBBBBBB"}
                  }
                }
              ],
              "nextPageToken": "NEXT-PAGE"
            }
            """.trimIndent()
        )
        val parsed = YoutubeLivePlatform.parseSubscriptionPage(root)
        assertNotNull(parsed)
        val page = parsed ?: return
        assertEquals(2, page.channels.size)
        assertEquals("UCAAAAAAAAAAAAAAAAAAAAAA", page.channels[0].channelId)
        assertEquals("Alpha Live", page.channels[0].title)
        assertEquals("https://yt3.ggpht.com/a.jpg", page.channels[0].avatarUrl)
        assertEquals("Beta Live", page.channels[1].title)
        assertNull(page.channels[1].avatarUrl)
        assertEquals("NEXT-PAGE", page.nextPageToken)

        assertNull("Data API error response must degrade", YoutubeLivePlatform.parseSubscriptionPage(obj("""{"error":{"code":403}}""")))
        val empty = YoutubeLivePlatform.parseSubscriptionPage(obj("""{"items":[]}"""))
        assertNotNull(empty)
        assertTrue(empty?.channels?.isEmpty() == true)
    }

    @Test
    fun subscriptionCollectionCapsPagesChannelsAndDedupes() {
        fun channel(index: Int) = YoutubeLivePlatform.SubscribedChannel(
            channelId = "UC" + index.toString().padStart(22, '0'),
            title = "Channel $index"
        )
        val page1 = YoutubeLivePlatform.SubscriptionPage((0 until 60).map { channel(it) }, "p2")
        val page2 = YoutubeLivePlatform.SubscriptionPage((50 until 110).map { channel(it) }, "p3")
        val page3 = YoutubeLivePlatform.SubscriptionPage((110 until 120).map { channel(it) }, "p4")

        val collected = YoutubeLivePlatform.collectSubscriptionChannels(listOf(page1, page2, page3))
        assertEquals(100, collected.size)
        assertEquals(YoutubeLivePlatform.SUBSCRIPTION_MAX_CHANNELS, collected.size)
        assertEquals(collected.size, collected.map { it.channelId }.distinct().size)
        assertEquals("UC" + "0".repeat(22), collected.first().channelId)
        assertTrue(collected.none { it.channelId == "UC" + 110.toString().padStart(22, '0') })

        val twoPagesOnly = YoutubeLivePlatform.collectSubscriptionChannels(
            listOf(
                YoutubeLivePlatform.SubscriptionPage(listOf(channel(1)), "p2"),
                YoutubeLivePlatform.SubscriptionPage(listOf(channel(2)), "p3"),
                YoutubeLivePlatform.SubscriptionPage(listOf(channel(3)), "p4")
            )
        )
        assertEquals(2, twoPagesOnly.size)
    }

    @Test
    fun subscriptionLiveCardsKeepOnlyConfirmedLiveChannels() {
        val channels = listOf(
            YoutubeLivePlatform.SubscribedChannel(
                "UCAAAAAAAAAAAAAAAAAAAAAA",
                "Alpha",
                "https://yt3.ggpht.com/a.jpg"
            ),
            YoutubeLivePlatform.SubscribedChannel("UCBBBBBBBBBBBBBBBBBBBBBB", "Beta"),
            YoutubeLivePlatform.SubscribedChannel("UCCCCCCCCCCCCCCCCCCCCCCC", "Gamma"),
            YoutubeLivePlatform.SubscribedChannel("UCDDDDDDDDDDDDDDDDDDDDDD", "Delta")
        )
        val cards = YoutubeLivePlatform.subscribedLiveCards(
            channels,
            mapOf(
                "UCAAAAAAAAAAAAAAAAAAAAAA" to "AAAAAAAAAAA",
                "UCBBBBBBBBBBBBBBBBBBBBBB" to "not-a-video",
                "UCCCCCCCCCCCCCCCCCCCCCCC" to "CCCCCCCCCCC"
            )
        )
        assertEquals(2, cards.size)
        assertEquals("AAAAAAAAAAA", cards[0].roomId)
        assertEquals("Alpha", cards[0].title)
        assertEquals("Alpha", cards[0].anchor)
        assertEquals("https://www.youtube.com/live/AAAAAAAAAAA", cards[0].sourceUrl)
        assertNotNull(cards[0].coverUrl)
        assertEquals("CCCCCCCCCCC", cards[1].roomId)
    }

    @Test
    fun subscriptionCardsMergeBeforeAnonymousAndDedupe() {
        fun card(roomId: String, title: String) = LiveCard(
            platform = "youtube",
            roomId = roomId,
            title = title,
            anchor = title,
            sourceUrl = "https://www.youtube.com/live/$roomId"
        )
        val merged = YoutubeLivePlatform.mergeSubscriptionCards(
            listOf(card("AAAAAAAAAAA", "Sub A"), card("BBBBBBBBBBB", "Sub B")),
            listOf(card("BBBBBBBBBBB", "Base B"), card("CCCCCCCCCCC", "Base C"))
        )
        assertEquals(
            listOf("AAAAAAAAAAA", "BBBBBBBBBBB", "CCCCCCCCCCC"),
            merged.map { it.roomId }
        )
        assertEquals("Sub B", merged[1].title)
    }

    @Test
    fun subscriptionTokenIsScopedToDataApiAndNeverSentToMedia() {
        val token = "ya29.fake-token"
        val auth = LiveAuth(tokens = mapOf("youtube" to token))
        assertTrue(YoutubeLivePlatform.subscriptionsEnabled(auth))
        assertFalse(YoutubeLivePlatform.subscriptionsEnabled(LiveAuth.NONE))
        assertFalse(
            YoutubeLivePlatform.subscriptionsEnabled(
                LiveAuth(tokens = mapOf("youtube" to "bad\r\nX-Evil: 1"))
            )
        )

        val url = YoutubeLivePlatform.subscriptionApiUrl()
        assertTrue(url.startsWith("https://www.googleapis.com/youtube/v3/subscriptions?"))
        assertTrue(url.contains("part=snippet"))
        assertTrue(url.contains("mine=true"))
        assertTrue(url.contains("maxResults=50"))
        assertTrue(url.contains("order=alphabetical"))
        assertTrue(YoutubeLivePlatform.tokenHostAllowed(url))
        assertTrue(YoutubeLivePlatform.subscriptionApiUrl("NEXT-TOKEN").endsWith("&pageToken=NEXT-TOKEN"))
        assertFalse(YoutubeLivePlatform.tokenHostAllowed("https://www.googleapis.com.evil.example/youtube/v3/subscriptions"))
        assertFalse(YoutubeLivePlatform.tokenHostAllowed("https://www.youtube.com/live"))
        assertFalse(YoutubeLivePlatform.tokenHostAllowed("https://googlevideo.com/x"))

        val dataHeaders = YoutubeLivePlatform.dataApiHeaders(token)
        assertEquals("Bearer $token", dataHeaders["Authorization"])
        assertFalse(YoutubeLivePlatform.dataApiHeaders("bad\r\nX-Evil: 1").containsKey("Authorization"))

        val page = YoutubeLivePlatform.pageHeaders("AAAAAAAAAAA", auth)
        assertFalse(page.containsKey("Authorization"))
        assertFalse(page.values.any { it.contains(token) })
        assertEquals("SOCS=CAI", page["Cookie"])

        val media = YoutubeLivePlatform.mediaHeaders("AAAAAAAAAAA")
        assertFalse(media.containsKey("Authorization"))
        assertFalse(media.containsKey("Cookie"))
        assertFalse(media.values.any { it.contains(token) })
    }

    @Test
    fun subscriptionCacheKeyIsTokenSeparatedAndDoesNotExposeToken() {
        val token = "ya29.fake-token"
        val key = YoutubeLivePlatform.subscriptionCacheKey(token)
        assertEquals(64, key.length)
        assertFalse(key.contains(token))
        assertEquals(key, YoutubeLivePlatform.subscriptionCacheKey(token))
        assertNotEquals(key, YoutubeLivePlatform.subscriptionCacheKey("ya29.other-token"))
    }
}
