package com.homenas.pico.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.NAS_MAIN_WINDOW
import com.homenas.pico.NAS_STAGE
import com.homenas.pico.NAS_VOLUME_WINDOW
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.ViewerPresentation
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.theme.NasColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import kotlinx.coroutines.launch

@Composable
fun HomePage() {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        NasAppStore.init(context)
    }

    val openVolumeForCurrent: () -> Unit = {
        if (NasAppStore.display3DMode == Display3DMode.FLAT_2D) {
            NasAppStore.set3DMode(Display3DMode.STEREO_FLAT)
        }
        NasAppStore.switchPresentation(ViewerPresentation.VOLUME_3D)
        navigator.openWindowContainer(NAS_VOLUME_WINDOW, tag = "media3d")
    }

    val openStageForCurrent: () -> Unit = {
        scope.launch {
            if (NasAppStore.display3DMode == Display3DMode.FLAT_2D && !NasAppStore.vrProjectionMode.isVr) {
                NasAppStore.set3DMode(Display3DMode.STEREO_CURVED)
            }
            NasAppStore.cinemaHudHidden = false
            NasAppStore.switchPresentation(ViewerPresentation.STAGE_3D)
            val res = navigator.openStage(NAS_STAGE, style = StageStyle.Mixed)
            if (res == OpenStageResult.Allowed) {
                navigator.closeWindowContainer(NAS_VOLUME_WINDOW)
                navigator.minimizeWindowContainer(NAS_MAIN_WINDOW)
            } else {
                NasAppStore.switchPresentation(ViewerPresentation.INLINE)
                NasAppStore.showToast("当前环境暂无法打开沉浸影院 ($res)")
            }
        }
    }

    LaunchedEffect(NasAppStore.pendingOpenStageNonce) {
        if (NasAppStore.pendingOpenStageNonce > 0 && NasAppStore.activeMedia != null) {
            openStageForCurrent()
        }
    }

    val windowShape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(windowShape)
            .background(NasColors.windowGradient, windowShape)
            .border(1.dp, NasColors.specularRimBrush, windowShape),
    ) {
        val activeMedia = NasAppStore.activeMedia
        when {
            !NasAppStore.canShowBrowser -> LoginView()
            activeMedia != null && NasAppStore.viewerPresentation != ViewerPresentation.NONE -> {
                InlineMediaViewer(
                    entry = activeMedia,
                    onOpenVolume3D = openVolumeForCurrent,
                    onOpenCinemaStage = openStageForCurrent,
                )
            }
            else -> {
                BrowserView(
                    onLaunchVolume3D = { entry ->
                        NasAppStore.onEntryClicked(
                            entry = entry,
                            launchDirect3DMode = Display3DMode.STEREO_FLAT,
                            presentation = ViewerPresentation.VOLUME_3D,
                        )
                        navigator.openWindowContainer(NAS_VOLUME_WINDOW, tag = "media3d")
                    },
                )
            }
        }

        if (NasAppStore.showPcDeployGuide) {
            PcServerDeployModal(onDismiss = { NasAppStore.showPcDeployGuide = false })
        }

        if (NasAppStore.showCloudMountModal) {
            CloudMountModal(
                editing = NasAppStore.editingCloudMount,
                onDismiss = { NasAppStore.closeCloudMountDialog() },
            )
        }

        if (NasAppStore.showWebBookmarkModal) {
            WebBookmarkModal(
                editing = NasAppStore.editingWebBookmark,
                onDismiss = { NasAppStore.closeWebBookmarkDialog() },
            )
        }

        // Subtle floating toast notification
        NasAppStore.toastMessage?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xEB1A2232))
                    .border(1.dp, NasColors.accentBorder, RoundedCornerShape(12.dp))
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            ) {
                Text(msg, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
