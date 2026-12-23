package com.saki.videocut.live.search

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.saki.videocut.R
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCard
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.reasonRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 直播发现页搜索的全部可观察状态。
 *
 * 首屏检索的协程交给调用方的 `LaunchedEffect` 托管（键 = 平台 + 检索目标 + 重试令牌），
 * 键一变 Compose 就取消上一个 Job —— 这同时满足「防抖」和「取消上一个请求」两条要求。
 * 「加载更多」不在 LaunchedEffect 里，所以由 [moreJob] 自己防重入。
 */
@Stable
class LiveSearchState(
    private val scope: CoroutineScope,
    /** 当前账号凭据；登录后重建本对象，换账号即换推荐 / 搜索结果。 */
    private val auth: LiveAuth = LiveAuth.NONE
) {

    var query by mutableStateOf("")
        private set

    /** 当前点选的分区；手改输入框会自动清掉它。 */
    var area by mutableStateOf<LiveAreaItem?>(null)
        private set

    var platformKey by mutableStateOf("")
        private set

    var cards by mutableStateOf<List<LiveCard>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var loadingMore by mutableStateOf(false)
        private set

    var failed by mutableStateOf(false)
        private set

    var endReached by mutableStateOf(false)
        private set

    /** 失败文案的资源 id；0 表示用通用文案。 */
    var errorRes by mutableIntStateOf(0)
        private set

    /** 每次 +1 都强制重新检索（键盘搜索键、重试）。 */
    var reloadToken by mutableIntStateOf(0)
        private set

    var areaDialogOpen by mutableStateOf(false)
        private set

    var areaGroups by mutableStateOf<List<LiveAreaGroup>>(emptyList())
        private set

    var areaLoading by mutableStateOf(false)
        private set

    var areaFailed by mutableStateOf(false)
        private set

    /** 键盘「搜索」键或分区点选后希望立刻发请求，跳过防抖。 */
    private var instant = false

    private var page = 1
    private var moreJob: Job? = null

    /** 每次首屏检索自增，用来让被取消的旧请求不要回写 loading。 */
    private var generation = 0

    val active: Boolean
        get() = query.isNotBlank() || area != null

    /** 当前生效的检索目标；输入为空且没选分区时为 null。 */
    fun target(): LiveSearchTarget? {
        val picked = area
        if (picked != null && query.trim() == picked.name) return LiveSearchTarget.Area(picked)
        val keyword = query.trim()
        if (keyword.isEmpty()) return null
        return LiveSearchTarget.Keyword(keyword)
    }

    /** 切换平台：清空关键词、分区、结果和分区缓存，直接回退到普通发现页。 */
    fun syncPlatform(key: String) {
        if (key == platformKey) return
        platformKey = key
        query = ""
        area = null
        moreJob?.cancel()
        moreJob = null
        generation += 1
        cards = emptyList()
        loading = false
        loadingMore = false
        failed = false
        endReached = false
        errorRes = 0
        page = 1
        areaGroups = emptyList()
        areaFailed = false
        areaLoading = false
        areaDialogOpen = false
        instant = false
    }

    fun onQueryChange(text: String) {
        if (text == query) return
        query = text
        val picked = area
        if (picked != null && text.trim() != picked.name) area = null
        if (text.trim().isEmpty() && area == null) clearResults()
    }

    /** 键盘上的搜索键：跳过防抖立刻检索。 */
    fun submitNow() {
        if (!active) return
        instant = true
        reloadToken += 1
    }

    fun pickArea(item: LiveAreaItem) {
        area = item
        query = item.name
        areaDialogOpen = false
        instant = true
        reloadToken += 1
    }

    fun clear() {
        query = ""
        area = null
        clearResults()
    }

    fun clearResults() {
        moreJob?.cancel()
        moreJob = null
        generation += 1
        cards = emptyList()
        loading = false
        loadingMore = false
        failed = false
        endReached = false
        errorRes = 0
        page = 1
    }

    /** 整页重试（错误态里的按钮）。 */
    fun retry() {
        if (!active) return
        instant = true
        reloadToken += 1
    }

    /** 页脚「加载失败」的点击：清掉错误态再续拉。 */
    fun retryMore() {
        if (!failed) return
        failed = false
        errorRes = 0
        loadMore()
    }

    fun openAreaDialog() {
        areaDialogOpen = true
        if (areaGroups.isEmpty() && !areaLoading) loadAreas()
    }

    fun closeAreaDialog() {
        areaDialogOpen = false
    }

    fun loadAreas() {
        if (areaLoading) return
        val key = platformKey
        if (key.isEmpty()) return
        scope.launch {
            areaLoading = true
            areaFailed = false
            try {
                areaGroups = LiveSearchApi.loadAreas(key, auth)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                areaGroups = emptyList()
                areaFailed = true
            } finally {
                areaLoading = false
            }
        }
    }

    /**
     * 首屏检索。必须由 LaunchedEffect 直接调用，这样键变化时它会被 cancel。
     * 防抖在函数内部用 [delay] 做，cancel 会立刻打断它。
     */
    suspend fun runFirstPage(platform: String, wanted: LiveSearchTarget) {
        val immediate = instant
        instant = false
        if (!immediate) delay(DEBOUNCE_MS)
        // 防抖窗口里可能已经换了平台、改了关键词、点了清除
        if (platform != platformKey) return
        if (target() != wanted) return
        generation += 1
        val mine = generation
        moreJob?.cancel()
        moreJob = null
        loading = true
        failed = false
        endReached = false
        errorRes = 0
        try {
            val result = LiveSearchApi.search(platform, wanted, 1, auth)
            cards = result.cards
            endReached = !result.hasMore
            page = 2
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            cards = emptyList()
            failed = true
            errorRes = errorResOf(e)
        } finally {
            if (mine == generation) loading = false
        }
    }

    /** 加载更多。三重防重入：失败态、已到底、已有在飞的请求。 */
    fun loadMore() {
        val wanted = target() ?: return
        if (loading || loadingMore || failed || endReached) return
        if (moreJob?.isActive == true) return
        val key = platformKey
        if (key.isEmpty()) return
        val next = page
        moreJob = scope.launch {
            loadingMore = true
            try {
                val result = LiveSearchApi.search(key, wanted, next, auth)
                if (key != platformKey || target() != wanted) return@launch
                val merged = LinkedHashMap<String, LiveCard>()
                cards.forEach { merged[it.roomId + "@" + it.platform] = it }
                result.cards.forEach { merged[it.roomId + "@" + it.platform] = it }
                cards = merged.values.toList()
                endReached = !result.hasMore
                page = next + 1
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                errorRes = errorResOf(e)
            } finally {
                loadingMore = false
                moreJob = null
            }
        }
    }

    private fun errorResOf(e: Throwable): Int = when (e) {
        is LiveException -> if (e.reasonRes != 0) e.reasonRes else R.string.live_search_error_generic
        else -> R.string.live_search_error_generic
    }

    companion object {
        /** 输入防抖；需求要求 ≥300ms。 */
        const val DEBOUNCE_MS = 320L
    }
}
