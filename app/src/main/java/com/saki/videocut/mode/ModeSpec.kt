package com.saki.videocut.mode

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.saki.videocut.R

/**
 * S0 契约：一个模式的静态描述。纯数据，不含状态，可在任意线程构造。
 */
data class ModeSpec(
    val mode: AppMode,
    @StringRes val title: Int,
    @StringRes val contentDescription: Int,
    @DrawableRes val iconOutline: Int,
    @DrawableRes val iconFilled: Int,
    val tabs: List<ModeTab>
)

/**
 * S0 契约：模式静态表。用查表替代注册表，避免初始化顺序与单例污染。
 */
object ModeSpecs {

    val VIDEO = ModeSpec(
        mode = AppMode.VIDEO,
        title = R.string.mode_video_title,
        contentDescription = R.string.mode_video_desc,
        iconOutline = R.drawable.ic_mode_video_outline,
        iconFilled = R.drawable.ic_mode_video_filled,
        tabs = listOf(
            ModeTab("home", R.string.tab_video_home, R.drawable.ic_tab_video_home),
            ModeTab("local", R.string.tab_video_local, R.drawable.ic_tab_video_local),
            ModeTab("history", R.string.tab_video_history, R.drawable.ic_tab_video_history)
        )
    )

    val FILE = ModeSpec(
        mode = AppMode.FILE,
        title = R.string.mode_file_title,
        contentDescription = R.string.mode_file_desc,
        iconOutline = R.drawable.ic_mode_file_outline,
        iconFilled = R.drawable.ic_mode_file_filled,
        tabs = listOf(
            ModeTab("extract", R.string.tab_file_extract, R.drawable.ic_tab_file_extract),
            ModeTab("download", R.string.tab_file_download, R.drawable.ic_tab_file_download),
            ModeTab("history", R.string.tab_file_history, R.drawable.ic_tab_file_history)
        )
    )

    val LIVE = ModeSpec(
        mode = AppMode.LIVE,
        title = R.string.mode_live_title,
        contentDescription = R.string.mode_live_desc,
        iconOutline = R.drawable.ic_mode_live_outline,
        iconFilled = R.drawable.ic_mode_live_filled,
        tabs = listOf(
            ModeTab("discover", R.string.tab_live_discover, R.drawable.ic_tab_live_discover),
            ModeTab("favorite", R.string.tab_live_favorite, R.drawable.ic_tab_live_favorite),
            ModeTab("history", R.string.tab_live_history, R.drawable.ic_tab_live_history)
        )
    )

    val PHOTO = ModeSpec(
        mode = AppMode.PHOTO,
        title = R.string.mode_photo_title,
        contentDescription = R.string.mode_photo_desc,
        iconOutline = R.drawable.ic_mode_photo_outline,
        iconFilled = R.drawable.ic_mode_photo_filled,
        tabs = listOf(
            ModeTab("gallery", R.string.tab_photo_gallery, R.drawable.ic_tab_photo_gallery),
            ModeTab("edit", R.string.tab_photo_edit, R.drawable.ic_tab_photo_edit),
            ModeTab("batch", R.string.tab_photo_batch, R.drawable.ic_tab_photo_batch)
        )
    )

    /** 顶栏图标顺序，也是模式切换的唯一顺序来源。 */
    val all: List<ModeSpec> = listOf(VIDEO, FILE, LIVE, PHOTO)

    fun of(mode: AppMode): ModeSpec = when (mode) {
        AppMode.VIDEO -> VIDEO
        AppMode.FILE -> FILE
        AppMode.LIVE -> LIVE
        AppMode.PHOTO -> PHOTO
    }
}
