package com.homenas.pico.content

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.homenas.pico.data.BrowseSource
import com.homenas.pico.data.CloudMount
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.LocalFileRepository
import com.homenas.pico.data.MediaFilter
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.SortField
import com.homenas.pico.data.ThumbnailCache
import com.homenas.pico.data.ViewMode
import com.homenas.pico.data.ViewerPresentation
import com.homenas.pico.data.formatBytes
import com.homenas.pico.data.formatDurationMs
import com.homenas.pico.data.formatMtime
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.DriveIcon
import com.homenas.pico.ui.FileKindIcon
import com.homenas.pico.ui.Glasses3DIcon
import com.homenas.pico.ui.GridListIcon
import com.homenas.pico.ui.NasCubeLogo
import com.homenas.pico.ui.PlayPauseIcon
import com.homenas.pico.ui.SearchGlyph
import com.homenas.pico.ui.kindColor
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasPill
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasSeekBar
import com.homenas.pico.ui.theme.NasSegmentedBar
import com.homenas.pico.ui.theme.NasTechBadge
import com.homenas.pico.ui.theme.NasTextPill
import com.homenas.pico.ui.theme.nasTextFieldColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle

@Composable
fun BrowserView(
    onLaunchVolume3D: (NasEntry) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && NasAppStore.isLocalMode) {
                NasAppStore.refreshLocalPermissionState(reloadIfChanged = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            Sidebar()
            Box(Modifier.width(1.dp).fillMaxHeight().background(NasColors.line))

            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (NasAppStore.isWebMode) {
                    WebBrowserView()
                } else {
                    TopBar()
                    Box(Modifier.fillMaxWidth().height(1.dp).background(NasColors.line))
                    Toolbar()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        FileContentArea(onLaunchVolume3D = onLaunchVolume3D)
                    }
                }
                if (NasAppStore.audioEntry != null) {
                    AudioMiniPlayerBar()
                }
            }
        }

        if (NasAppStore.textPreviewEntry != null) {
            TextPreviewModal()
        }
    }
}

@Composable
private fun Sidebar() {
    Column(
        modifier = Modifier
            .width(284.dp)
            .fillMaxHeight()
            .background(NasColors.sidebar)
            .padding(horizontal = 16.dp, vertical = 18.dp),
    ) {
        // Brand
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(bottom = 14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(NasColors.accentGradient),
                contentAlignment = Alignment.Center,
            ) {
                NasCubeLogo(size = 26.dp)
            }
            Column(Modifier.weight(1f)) {
                Text("HomeNAS", color = NasColors.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val statusColor = when {
                        NasAppStore.isLocalMode && !NasAppStore.localHasAllFilesAccess -> NasColors.warn
                        NasAppStore.isCloudMode -> NasColors.hdrGold
                        NasAppStore.isWebMode -> NasColors.stereoLight
                        else -> NasColors.ok
                    }
                    val statusText = when {
                        NasAppStore.isLocalMode && !NasAppStore.localHasAllFilesAccess -> "PICO 本机 · 待授权"
                        NasAppStore.isLocalMode -> "PICO 本机 · 只读"
                        NasAppStore.isCloudMode -> "云端网盘 · ${NasAppStore.cloudMounts.size} 个挂载"
                        NasAppStore.isWebMode -> "3D / VR 空间浏览器"
                        else -> NasAppStore.hostName + if (NasAppStore.readonly) " · 只读" else ""
                    }
                    Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                    Text(
                        text = statusText,
                        color = NasColors.muted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 2x2 Spatial Source Switcher: PC NAS / Local / Cloud Drives / 3D-VR Web Browser
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NasTextPill(
                    text = BrowseSource.NAS.label,
                    selected = NasAppStore.browseSource == BrowseSource.NAS,
                    accent = NasColors.accentLight,
                    onClick = { NasAppStore.switchBrowseSource(BrowseSource.NAS) },
                    height = 42.dp,
                    fontSize = 13.5.sp,
                    modifier = Modifier.weight(1f),
                )
                NasTextPill(
                    text = BrowseSource.LOCAL.label,
                    selected = NasAppStore.browseSource == BrowseSource.LOCAL,
                    accent = NasColors.stereo,
                    onClick = { NasAppStore.switchBrowseSource(BrowseSource.LOCAL) },
                    height = 42.dp,
                    fontSize = 13.5.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NasTextPill(
                    text = BrowseSource.CLOUD.label,
                    selected = NasAppStore.browseSource == BrowseSource.CLOUD,
                    accent = NasColors.hdrGold,
                    onClick = { NasAppStore.switchBrowseSource(BrowseSource.CLOUD) },
                    height = 42.dp,
                    fontSize = 13.5.sp,
                    modifier = Modifier.weight(1f),
                )
                NasTextPill(
                    text = BrowseSource.WEB.label,
                    selected = NasAppStore.browseSource == BrowseSource.WEB,
                    accent = NasColors.ok,
                    onClick = { NasAppStore.switchBrowseSource(BrowseSource.WEB) },
                    height = 42.dp,
                    fontSize = 13.5.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (NasAppStore.isCloudMode) {
                NasPrimaryButton(
                    text = "+ 挂载网盘 / 粘贴直链",
                    onClick = { NasAppStore.openAddCloudMountDialog() },
                    height = 46.dp,
                    fontSize = 13.5.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "已挂载网盘 (${NasAppStore.cloudMounts.size})",
                    color = NasColors.muted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
                if (NasAppStore.cloudMounts.isEmpty()) {
                    Text(
                        text = "支持 WebDAV、AList/OpenList 聚合网盘，及直链 / M3U 片单。",
                        color = NasColors.muted.copy(alpha = 0.85f),
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                } else {
                    NasAppStore.cloudMounts.forEach { mount ->
                        SidebarCloudMountCard(
                            mount = mount,
                            selected = NasAppStore.activeCloudMountId == mount.id,
                            onSelect = { NasAppStore.openCloudMount(mount) },
                            onEdit = { NasAppStore.openAddCloudMountDialog(mount) },
                            onDelete = { NasAppStore.deleteCloudMount(mount.id) },
                        )
                    }
                }
            } else if (NasAppStore.isWebMode) {
                val live3D = NasAppStore.webInline3DEntry != null
                val resolving = NasAppStore.webResolving3D
                val capShape = RoundedCornerShape(14.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(capShape)
                        .background(if (live3D) NasColors.stereoSoft else Color(0x16FFFFFF), capShape)
                        .border(1.25.dp, if (live3D) NasColors.stereoBorder else Color(0x28FFFFFF), capShape)
                        .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                        .clickable(enabled = !resolving) { NasAppStore.requestToggleWebInline3D() }
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = when {
                            resolving -> "正在提取视频流..."
                            live3D -> "页内实时 2D→3D · 播放中"
                            else -> "页内实时 2D→3D"
                        },
                        color = if (live3D) NasColors.stereoLight else Color.White,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (live3D) "正在原生 GPU 3D 播放，点击返回网页" else "点开网页视频后点此直接页内转 3D",
                        color = NasColors.muted,
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "书签 (${NasAppStore.webBookmarks.size})",
                        color = NasColors.muted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    NasTextPill(
                        text = "+ 添加书签",
                        selected = true,
                        accent = NasColors.accentLight,
                        onClick = { NasAppStore.openAddWebBookmarkDialog() },
                        height = 34.dp,
                        minWidth = 82.dp,
                        fontSize = 12.sp,
                    )
                }
                if (NasAppStore.webBookmarks.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "暂无书签，点上方「+ 添加书签」或地址栏 ☆ 收藏当前网页。",
                            color = NasColors.muted.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                        )
                        NasTextPill(
                            text = "恢复默认（B站）",
                            onClick = { NasAppStore.restoreDefaultWebBookmarks() },
                            height = 36.dp,
                            fontSize = 12.sp,
                        )
                    }
                } else {
                    NasAppStore.webBookmarks.forEach { bm ->
                        val active = NasAppStore.normalizeBookmarkUrlKey(NasAppStore.webCurrentUrl)
                            .startsWith(NasAppStore.normalizeBookmarkUrlKey(bm.url))
                        val shape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 46.dp)
                                .clip(shape)
                                .background(if (active) NasColors.accentSoft else Color(0x10FFFFFF), shape)
                                .border(1.dp, if (active) NasColors.accentBorder else Color(0x18FFFFFF), shape)
                                .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                                .clickable { NasAppStore.requestWebNavigate(bm.url) }
                                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = bm.title,
                                    color = if (active) Color.White else NasColors.text,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (bm.tag.isNotBlank()) {
                                    Text(
                                        text = bm.tag,
                                        color = if (active) NasColors.accentLight else NasColors.muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                            NasTextPill(
                                text = "✎",
                                onClick = { NasAppStore.openAddWebBookmarkDialog(bm) },
                                height = 32.dp,
                                minWidth = 32.dp,
                                fontSize = 12.sp,
                            )
                            NasTextPill(
                                text = "✕",
                                accent = NasColors.danger,
                                onClick = { NasAppStore.deleteWebBookmark(bm.id) },
                                height = 32.dp,
                                minWidth = 32.dp,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            } else {
                if (NasAppStore.quickLinks.isNotEmpty()) {
                    Text(
                        text = "快捷访问",
                        color = NasColors.muted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    NasAppStore.quickLinks.forEach { link ->
                        val selected = NasAppStore.currentPath.equals(link.path, ignoreCase = true) &&
                            NasAppStore.activeSearchTerm.isBlank()
                        val shape = RoundedCornerShape(14.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(shape)
                                .background(if (selected) NasColors.accentSoft else Color(0x10FFFFFF), shape)
                                .border(
                                    if (selected) 1.5.dp else 1.dp,
                                    if (selected) NasColors.accentBorder else Color(0x18FFFFFF),
                                    shape,
                                )
                                .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                                .clickable { NasAppStore.openFolder(link.path) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            FileKindIcon(FileKind.FOLDER, size = 22.dp)
                            Text(
                                text = link.name,
                                color = if (selected) Color.White else NasColors.text,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                Text(
                    text = if (NasAppStore.isLocalMode) "本机存储" else "电脑磁盘",
                    color = NasColors.muted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                NasAppStore.drives.forEach { drive ->
                    val isCurrentDrive = NasAppStore.currentPath.startsWith(drive.path, ignoreCase = true)
                    val exact = NasAppStore.currentPath.equals(drive.path, ignoreCase = true)
                    val shape = RoundedCornerShape(14.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 68.dp)
                            .clip(shape)
                            .background(
                                when {
                                    exact -> NasColors.accentSoft
                                    isCurrentDrive -> Color(0x1AFFFFFF)
                                    else -> Color(0x10FFFFFF)
                                },
                                shape,
                            )
                            .border(
                                if (exact) 1.5.dp else 1.dp,
                                if (exact) NasColors.accentBorder else Color(0x1EFFFFFF),
                                shape,
                            )
                            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                            .clickable { NasAppStore.openFolder(drive.path) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            DriveIcon(size = 19.dp, color = if (exact) NasColors.accentLight else NasColors.text)
                            Text(
                                text = drive.displayTitle,
                                color = if (exact) Color.White else NasColors.text,
                                fontSize = 15.sp,
                                fontWeight = if (exact) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(Color(0x28FFFFFF))
                        ) {
                            val barColor = when {
                                drive.usedRatio > 0.90f -> NasColors.danger
                                drive.usedRatio > 0.78f -> NasColors.warn
                                else -> NasColors.accent
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(drive.usedRatio.coerceIn(0.02f, 1f))
                                    .clip(CircleShape)
                                    .background(barColor)
                            )
                        }
                        Text(
                            text = if (drive.total > 0L) {
                                "可用 ${formatBytes(drive.free)} / 共 ${formatBytes(drive.total)}"
                            } else {
                                drive.path
                            },
                            color = NasColors.muted,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        if (NasAppStore.viewerPresentation == ViewerPresentation.VOLUME_3D && NasAppStore.activeMedia != null) {
            Spacer(Modifier.height(10.dp))
            val bShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(bShape)
                    .background(NasColors.stereoSoft, bShape)
                    .border(1.5.dp, NasColors.stereoBorder, bShape)
                    .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                    .clickable { NasAppStore.switchPresentation(ViewerPresentation.INLINE) }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("3D 独立窗播放中 · 点此切回", color = NasColors.stereoLight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = NasAppStore.activeMedia?.name.orEmpty(),
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(NasColors.line))
        Spacer(Modifier.height(10.dp))

        NasTextPill(
            text = "电脑端一键部署 · 导出安装包",
            selected = NasAppStore.showPcDeployGuide,
            accent = NasColors.hdrGold,
            onClick = { NasAppStore.showPcDeployGuide = true },
            modifier = Modifier.fillMaxWidth(),
            height = 44.dp,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(10.dp))

        if (NasAppStore.browseSource != BrowseSource.NAS && !NasAppStore.isAuthed) {
            Text(
                text = when (NasAppStore.browseSource) {
                    BrowseSource.CLOUD -> "当前处于云端网盘独立模式"
                    BrowseSource.WEB -> "当前处于 3D/VR 空间浏览器模式"
                    else -> "当前处于离线本地浏览模式"
                },
                color = NasColors.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            NasTextPill(
                text = "登录电脑 NAS",
                selected = true,
                onClick = { NasAppStore.returnToLoginFromLocal() },
                height = 48.dp,
                fontSize = 14.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = NasAppStore.serverUrl.removePrefix("http://").removePrefix("https://"),
                color = NasColors.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            NasTextPill(
                text = "切换 / 退出登录",
                onClick = { NasAppStore.logout() },
                height = 48.dp,
                fontSize = 14.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SidebarCloudMountCard(
    mount: CloudMount,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) Color(0x28F5A962) else Color(0x10FFFFFF), shape)
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) NasColors.hdrGold.copy(alpha = 0.72f) else Color(0x1EFFFFFF),
                shape,
            )
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .clickable(onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = mount.name,
                color = if (selected) Color.White else NasColors.text,
                fontSize = 14.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            NasTechBadge(mount.type.shortLabel, NasColors.hdrGold)
        }
        Text(
            text = mount.url.removePrefix("https://").removePrefix("http://"),
            color = NasColors.muted,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NasTextPill("编辑", onClick = onEdit, height = 30.dp, minWidth = 50.dp, fontSize = 11.5.sp)
            NasTextPill("移除", onClick = onDelete, height = 30.dp, minWidth = 50.dp, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun TopBar() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
            .background(Color(0xD60C1018))
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val canGoUp = NasAppStore.parentPath.isNotBlank() || NasAppStore.activeSearchTerm.isNotBlank()
        NasTextPill(
            text = if (NasAppStore.activeSearchTerm.isNotBlank()) "← 返回目录" else "↑ 上级",
            onClick = { NasAppStore.goUp() },
            enabled = canGoUp,
            height = 50.dp,
            minWidth = 96.dp,
            fontSize = 15.sp,
        )

        // Breadcrumbs with generous eye-tracking hit boxes
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (NasAppStore.activeSearchTerm.isNotBlank()) {
                Text(
                    text = "搜索 “${NasAppStore.activeSearchTerm}”",
                    color = NasColors.accentLight,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            } else {
                NasAppStore.crumbs.forEachIndexed { idx, crumb ->
                    val isLast = idx == NasAppStore.crumbs.lastIndex
                    if (idx > 0) {
                        Text("›", color = NasColors.muted, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 2.dp))
                    }
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(shape)
                            .background(if (isLast) Color(0x24FFFFFF) else Color(0x0EFFFFFF), shape)
                            .spatialHoverEffect(style = SpatialHoverStyle.Highlight, enabled = !isLast)
                            .clickable(enabled = !isLast) { NasAppStore.openFolder(crumb.path) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = crumb.name,
                            color = if (isLast) Color.White else NasColors.textSoft,
                            fontSize = 15.sp,
                            fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Recursive search box
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextField(
                value = NasAppStore.searchQuery,
                onValueChange = { NasAppStore.updateSearchInput(it) },
                modifier = Modifier.width(240.dp),
                placeholder = { Text("搜索当前文件夹...", color = NasColors.muted, fontSize = 14.sp) },
                leadingContent = { SearchGlyph(size = 16.dp) },
                singleLine = true,
                cornerRadius = 14.dp,
                colors = nasTextFieldColors(),
                textStyle = TextStyle(color = NasColors.text, fontSize = 15.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { NasAppStore.submitSearch() }),
            )
            if (NasAppStore.searchQuery.isNotBlank()) {
                NasTextPill(
                    text = if (NasAppStore.isSearching) "搜索中" else "搜索",
                    selected = true,
                    onClick = { NasAppStore.submitSearch() },
                    height = 50.dp,
                    fontSize = 15.sp,
                )
            }
            if (NasAppStore.activeSearchTerm.isNotBlank()) {
                NasTextPill(
                    text = "清除",
                    onClick = { NasAppStore.clearSearch() },
                    height = 50.dp,
                    fontSize = 15.sp,
                )
            }
            NasTextPill(
                text = "刷新",
                onClick = { NasAppStore.refreshCurrentFolder() },
                height = 50.dp,
                minWidth = 78.dp,
                fontSize = 15.sp,
            )
        }
    }
}

@Composable
private fun Toolbar() {
    val entries = NasAppStore.visibleEntries
    val mediaCount = NasAppStore.rawEntries.count { it.isPlayableMedia }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xBA090D14))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NasSegmentedBar(
            options = MediaFilter.entries,
            selected = NasAppStore.mediaFilter,
            labelOf = { f ->
                if (f == MediaFilter.MEDIA && mediaCount > 0) "${f.label} ($mediaCount)" else f.label
            },
            onSelect = { NasAppStore.updateMediaFilter(it) },
            height = 44.dp,
            itemMinWidth = 60.dp,
            fontSize = 13.5.sp,
            activeTint = if (NasAppStore.mediaFilter in listOf(MediaFilter.MEDIA, MediaFilter.IMAGE, MediaFilter.VIDEO)) {
                NasColors.stereo
            } else {
                Color.White
            },
        )

        Text(
            text = "${entries.size} 项" + if (NasAppStore.totalSizeText.isNotBlank() && NasAppStore.activeSearchTerm.isBlank()) " · ${NasAppStore.totalSizeText}" else "",
            color = NasColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        NasSegmentedBar(
            options = SortField.entries,
            selected = NasAppStore.sortField,
            labelOf = { sf ->
                val active = NasAppStore.sortField == sf
                if (active) sf.label + (if (NasAppStore.sortDesc) " ↓" else " ↑") else sf.label
            },
            onSelect = { NasAppStore.updateSort(it) },
            height = 44.dp,
            itemMinWidth = 58.dp,
            fontSize = 13.sp,
        )

        NasPill(
            onClick = { NasAppStore.toggleViewMode() },
            height = 44.dp,
            minWidth = 84.dp,
            padding = PaddingValues(horizontal = 14.dp),
        ) {
            GridListIcon(isGrid = NasAppStore.viewMode == ViewMode.GRID, size = 16.dp)
            Text(NasAppStore.viewMode.label, color = NasColors.textSoft, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun FileContentArea(onLaunchVolume3D: (NasEntry) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (NasAppStore.isLocalMode && !NasAppStore.localHasAllFilesAccess) {
            LocalStoragePermissionBanner()
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                NasAppStore.isCloudMode && NasAppStore.cloudMounts.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.width(620.dp).padding(24.dp),
                        ) {
                            FileKindIcon(FileKind.FOLDER, size = 60.dp)
                            Text(
                                text = "挂载你的云端网盘与在线片源",
                                color = Color.White,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "原生支持 WebDAV（群晖 / 飞牛 / 极空间 / 坚果云 / 阿里·夸克 WebDAV）、AList / OpenList 聚合网盘，以及直链视频·图片 URL / M3U 片单 / HTTP 目录索引。挂载后即可直接 3D / VR 180° / VR 360° 沉浸播放！",
                                color = NasColors.textSoft,
                                fontSize = 14.5.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            NasPrimaryButton(
                                text = "+ 立即挂载网盘 / 粘贴直链",
                                stereoAccent = true,
                                onClick = { NasAppStore.openAddCloudMountDialog() },
                                height = 52.dp,
                                minWidth = 240.dp,
                                fontSize = 15.5.sp,
                            )
                        }
                    }
                }
                NasAppStore.isLoadingList -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (NasAppStore.isSearching) "正在递归搜索文件..." else "正在读取文件夹...",
                            color = NasColors.textSoft,
                            fontSize = 17.sp,
                        )
                    }
                }
                NasAppStore.listError != null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(NasAppStore.listError ?: "读取失败", color = NasColors.danger, fontSize = 17.sp)
                            NasTextPill("重试", selected = true, onClick = { NasAppStore.refreshCurrentFolder() }, height = 52.dp, minWidth = 120.dp, fontSize = 16.sp)
                        }
                    }
                }
                NasAppStore.visibleEntries.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            FileKindIcon(FileKind.FOLDER, size = 56.dp)
                            Text(
                                text = when {
                                    NasAppStore.activeSearchTerm.isNotBlank() -> "未找到匹配文件"
                                    NasAppStore.isLocalMode && !NasAppStore.localHasAllFilesAccess ->
                                        "当前目录为空，或尚未授予完整存储访问权限"
                                    else -> "这里没有符合筛选的文件"
                                },
                                color = NasColors.muted,
                                fontSize = 17.sp,
                            )
                            if (NasAppStore.mediaFilter != MediaFilter.ALL) {
                                NasTextPill("显示全部文件", onClick = { NasAppStore.updateMediaFilter(MediaFilter.ALL) }, height = 50.dp, fontSize = 15.sp)
                            }
                        }
                    }
                }
                NasAppStore.viewMode == ViewMode.GRID -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 204.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(18.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(NasAppStore.visibleEntries, key = { it.path }) { entry ->
                            FileGridCard(entry = entry, onLaunchVolume3D = onLaunchVolume3D)
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(NasAppStore.visibleEntries, key = { it.path }) { entry ->
                            FileListRow(entry = entry, onLaunchVolume3D = onLaunchVolume3D)
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}

@Composable
private fun LocalStoragePermissionBanner() {
    val context = LocalContext.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .clip(shape)
            .background(Color(0x28F5A962), shape)
            .border(1.dp, NasColors.warn.copy(alpha = 0.55f), shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (NasAppStore.localHasMediaPermission) {
                    "已授权影音读取 · 如需浏览字幕/文本/全部文件请开启“所有文件访问”"
                } else {
                    "需要存储权限以浏览头显内的视频、图片、字幕与文档"
                },
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "未授权前也可直接打开左侧“应用目录”",
                color = NasColors.muted,
                fontSize = 12.sp,
            )
        }
        NasTextPill(
            text = "去系统授权",
            selected = true,
            accent = NasColors.warn,
            onClick = {
                val ok = runCatching {
                    context.startActivity(LocalFileRepository.buildAllFilesSettingsIntent(context))
                }.isSuccess
                if (!ok) {
                    NasAppStore.showToast("无法打开系统授权页，请在 PICO 设置 → 应用权限中开启存储权限")
                }
            },
            height = 44.dp,
            fontSize = 13.5.sp,
        )
        if (!NasAppStore.localHasMediaPermission) {
            NasTextPill(
                text = "仅授权影音",
                onClick = {
                    val act = context.findActivityOrNull()
                    if (act != null) {
                        runCatching { act.requestPermissions(LocalFileRepository.MEDIA_PERMISSIONS, 1001) }
                            .onFailure { NasAppStore.showToast("请求权限失败：${it.message}") }
                    } else {
                        NasAppStore.showToast("请点击“去系统授权”开启文件权限")
                    }
                },
                height = 44.dp,
                fontSize = 13.5.sp,
            )
        }
        NasTextPill(
            text = "已授权·刷新",
            onClick = { NasAppStore.refreshCurrentFolder() },
            height = 44.dp,
            fontSize = 13.5.sp,
        )
    }
}

@Composable
private fun rememberThumbnail(entry: NasEntry): ImageBitmap? {
    if (!ThumbnailCache.supportsThumbnail(entry)) return null
    val key = ThumbnailCache.cacheKey(NasAppStore.api, entry, 320)
    var bmp by remember(key) { mutableStateOf(ThumbnailCache.get(key)) }
    LaunchedEffect(key) {
        if (bmp == null) {
            bmp = ThumbnailCache.getOrLoad(NasAppStore.api, entry, 320)
        }
    }
    return bmp
}

@Composable
private fun FileGridCard(entry: NasEntry, onLaunchVolume3D: (NasEntry) -> Unit) {
    val thumb = rememberThumbnail(entry)
    val shape = RoundedCornerShape(18.dp)
    val tint = kindColor(entry.kind)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NasColors.panel, shape)
            .border(1.dp, NasColors.lineBright.copy(alpha = 0.7f), shape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .clickable { NasAppStore.onEntryClicked(entry) }
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.30f)
                .clip(RoundedCornerShape(13.dp))
                .background(
                    if (thumb != null) Color(0xFF0A0D12)
                    else tint.copy(alpha = 0.09f)
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                FileKindIcon(entry.kind, size = 54.dp)
            }

            if (!entry.isDir && entry.ext.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xC80B0E14))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = entry.ext.uppercase(),
                        color = tint,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Large easy-to-gaze 3D pop-out pill
            if (entry.isPlayableMedia) {
                val pillShape = RoundedCornerShape(14.dp)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .height(42.dp)
                        .defaultMinSize(minWidth = 74.dp)
                        .clip(pillShape)
                        .background(NasColors.stereoGradient, pillShape)
                        .border(1.5.dp, Color(0x66FFFFFF), pillShape)
                        .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                        .clickable { onLaunchVolume3D(entry) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                ) {
                    Glasses3DIcon(size = 16.dp)
                    Text("3D", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = entry.name,
            color = NasColors.text,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = when {
                entry.rel.isNotBlank() && entry.rel != entry.name -> entry.rel
                entry.isDir -> "文件夹"
                else -> entry.sizeText.ifBlank { formatBytes(entry.size) }
            },
            color = NasColors.muted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FileListRow(entry: NasEntry, onLaunchVolume3D: (NasEntry) -> Unit) {
    val thumb = rememberThumbnail(entry)
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 72.dp)
            .clip(shape)
            .background(NasColors.panel, shape)
            .border(1.dp, NasColors.lineBright.copy(alpha = 0.65f), shape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .clickable { NasAppStore.onEntryClicked(entry) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(kindColor(entry.kind).copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                FileKindIcon(entry.kind, size = 28.dp)
            }
        }

        Column(Modifier.weight(1f)) {
            Text(
                text = entry.name,
                color = NasColors.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.rel.isNotBlank() && entry.rel != entry.name) {
                Text(entry.rel, color = NasColors.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        Text(
            text = entry.kind.label,
            color = kindColor(entry.kind),
            fontSize = 13.sp,
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = if (entry.isDir) "—" else entry.sizeText.ifBlank { formatBytes(entry.size) },
            color = NasColors.textSoft,
            fontSize = 14.sp,
            modifier = Modifier.width(94.dp),
        )
        Text(
            text = formatMtime(entry.mtime),
            color = NasColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.width(142.dp),
        )

        if (entry.isPlayableMedia) {
            NasPill(
                onClick = { onLaunchVolume3D(entry) },
                selected = true,
                accent = NasColors.stereo,
                height = 46.dp,
                minWidth = 98.dp,
                padding = PaddingValues(horizontal = 14.dp),
            ) {
                Glasses3DIcon(size = 16.dp)
                Text("3D 窗", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            NasTextPill(
                text = "2D",
                onClick = { NasAppStore.onEntryClicked(entry, Display3DMode.FLAT_2D, ViewerPresentation.INLINE) },
                height = 46.dp,
                minWidth = 68.dp,
                fontSize = 14.sp,
            )
        } else {
            Spacer(Modifier.width(180.dp))
        }
    }
}

@Composable
private fun AudioMiniPlayerBar() {
    val entry = NasAppStore.audioEntry ?: return
    val duration = NasAppStore.audioDurationMs.coerceAtLeast(1L)
    val frac = (NasAppStore.audioPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF0151C28))
            .border(1.dp, NasColors.lineBright)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FileKindIcon(FileKind.AUDIO, size = 30.dp)
        Column(Modifier.width(220.dp)) {
            Text(entry.name, color = NasColors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = NasAppStore.audioError
                    ?: if (NasAppStore.audioBuffering) "正在缓冲..."
                    else if (entry.isLocal) "本地音频播放" else "在线音频播放",
                color = if (NasAppStore.audioError != null) NasColors.danger else NasColors.audioTint,
                fontSize = 12.sp,
            )
        }
        NasPill(
            onClick = { NasAppStore.toggleAudioPlayPause() },
            selected = NasAppStore.audioPlaying,
            accent = NasColors.audioTint,
            height = 48.dp,
            minWidth = 94.dp,
        ) {
            PlayPauseIcon(NasAppStore.audioPlaying, size = 16.dp)
            Text(if (NasAppStore.audioPlaying) "暂停" else "播放", color = Color.White, fontSize = 14.sp)
        }
        Text(formatDurationMs(NasAppStore.audioPositionMs), color = NasColors.textSoft, fontSize = 13.sp, modifier = Modifier.width(50.dp))
        NasSeekBar(
            value = frac,
            enabled = NasAppStore.audioDurationMs > 0L,
            onValueChange = { NasAppStore.seekAudio((it * duration).toLong()) },
            onValueChangeFinished = { NasAppStore.seekAudio((it * duration).toLong()) },
            accent = NasColors.audioTint,
            height = 48.dp,
            modifier = Modifier.weight(1f),
        )
        Text(formatDurationMs(NasAppStore.audioDurationMs), color = NasColors.muted, fontSize = 13.sp, modifier = Modifier.width(50.dp))
        NasTextPill("关闭", onClick = { NasAppStore.stopAudio() }, height = 48.dp, minWidth = 78.dp, fontSize = 14.sp)
    }
}

@Composable
private fun TextPreviewModal() {
    val entry = NasAppStore.textPreviewEntry ?: return
    val cardShape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xC206080C))
            .clickable { NasAppStore.closeTextPreview() }
            .padding(36.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(cardShape)
                .background(Brush.verticalGradient(listOf(Color(0xFA171E2A), Color(0xFA10151E))), cardShape)
                .border(1.dp, NasColors.glassRim, cardShape)
                .clickable(enabled = false) {}
                .padding(22.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FileKindIcon(FileKind.TEXT, size = 26.dp)
                Column(Modifier.weight(1f)) {
                    Text(entry.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = entry.sizeText + if (NasAppStore.textPreviewTruncated) " · 仅预览前 512 KB" else "",
                        color = NasColors.muted,
                        fontSize = 13.sp,
                    )
                }
                NasTextPill("关闭", onClick = { NasAppStore.closeTextPreview() }, height = 50.dp, minWidth = 92.dp, fontSize = 15.sp)
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(NasColors.line))
            Spacer(Modifier.height(14.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0A0D13))
                    .border(1.dp, NasColors.line, RoundedCornerShape(14.dp))
                    .padding(18.dp),
            ) {
                when {
                    NasAppStore.textPreviewLoading -> {
                        Text("正在读取文本...", color = NasColors.muted, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
                    }
                    NasAppStore.textPreviewError != null -> {
                        Text(NasAppStore.textPreviewError!!, color = NasColors.danger, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
                    }
                    else -> {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Text(
                                text = NasAppStore.textPreviewContent,
                                color = NasColors.text,
                                fontSize = 15.sp,
                                lineHeight = 23.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}
