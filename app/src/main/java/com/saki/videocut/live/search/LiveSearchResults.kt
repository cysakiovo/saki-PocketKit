package com.saki.videocut.live.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.live.LiveCard
import com.saki.videocut.live.LivePlazaCard
import com.saki.videocut.live.PlazaEmpty
import com.saki.videocut.live.PlazaError
import com.saki.videocut.live.PlazaFooter
import com.saki.videocut.live.PlazaLoading

/**
 * 搜索结果区，替换发现页原来的网格。
 *
 * 卡片和页脚直接复用 LivePlazaScreen 里的组件（可见性已从 private 放到 internal），
 * 这样封面加载、在线人数格式、空/错态文案和发现页完全一致。
 */
@Composable
fun LiveSearchResults(
    state: LiveSearchState,
    onOpen: (LiveCard) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        when {
            state.cards.isEmpty() && state.failed -> PlazaError(
                message = stringResource(
                    if (state.errorRes != 0) state.errorRes else R.string.live_search_error_generic
                ),
                action = stringResource(R.string.live_plaza_retry),
                onAction = { state.retry() }
            )

            state.cards.isEmpty() && state.loading -> PlazaLoading(
                text = stringResource(R.string.live_search_loading)
            )

            state.cards.isEmpty() -> PlazaEmpty(
                text = stringResource(R.string.live_search_empty)
            )

            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items = state.cards, key = { it.roomId + "@" + it.platform }) { card ->
                    LivePlazaCard(card = card, onClick = { onOpen(card) })
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    PlazaFooter(
                        loading = state.loadingMore,
                        failed = state.failed,
                        endReached = state.endReached,
                        total = state.cards.size,
                        onRetry = { state.retryMore() },
                        onLoadMore = { state.loadMore() }
                    )
                }
            }
        }
    }
}
