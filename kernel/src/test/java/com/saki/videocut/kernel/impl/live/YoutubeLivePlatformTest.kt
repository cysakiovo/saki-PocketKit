package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
