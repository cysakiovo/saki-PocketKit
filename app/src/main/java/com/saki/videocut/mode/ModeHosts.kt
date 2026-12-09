package com.saki.videocut.mode

import androidx.compose.runtime.Composable
import com.saki.videocut.filemode.FileModeHost
import com.saki.videocut.live.LiveModeHost
import com.saki.videocut.photo.PhotoModeHost
import com.saki.videocut.video.VideoModeHost

/**
 * S0 契约：模式内容分发。AppShell 只认这一个入口，新增模式时只改这里与 ModeSpecs。
 */
object ModeHosts {

    @Composable
    fun Content(env: ModeEnv) {
        when (env.spec.mode) {
            AppMode.VIDEO -> VideoModeHost(env)
            AppMode.FILE -> FileModeHost(env)
            AppMode.LIVE -> LiveModeHost(env)
            AppMode.PHOTO -> PhotoModeHost(env)
        }
    }
}
