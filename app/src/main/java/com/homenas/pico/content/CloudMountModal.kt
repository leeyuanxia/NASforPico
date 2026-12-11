package com.homenas.pico.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.CloudDriveRepository
import com.homenas.pico.data.CloudMount
import com.homenas.pico.data.CloudMountType
import com.homenas.pico.data.VideoInputFormat
import com.homenas.pico.data.VrProjectionMode
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasSegmentedBar
import com.homenas.pico.ui.theme.NasTextPill
import com.homenas.pico.ui.theme.nasTextFieldColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import kotlinx.coroutines.launch

/**
 * Obsidian Glass modal for mounting cloud drives (**WebDAV**, **AList / OpenList**, or **Direct
 * Media Links / M3U Playlists / HTTP Directories**) and instant-playing pasted 3D/VR URLs.
 */
@Composable
fun CloudMountModal(
    editing: CloudMount?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var mountType by remember(editing) { mutableStateOf(editing?.type ?: CloudMountType.WEBDAV) }
    var name by remember(editing) { mutableStateOf(editing?.name.orEmpty()) }
    var url by remember(editing) { mutableStateOf(editing?.url.orEmpty()) }
    var username by remember(editing) { mutableStateOf(editing?.username.orEmpty()) }
    var password by remember(editing) { mutableStateOf(editing?.password.orEmpty()) }
    var extraHeaders by remember(editing) { mutableStateOf(editing?.extraHeaders.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }

    fun buildCandidate(): CloudMount? {
        val cleanUrl = CloudDriveRepository.normalizeHttpUrl(url)
        if (cleanUrl.isBlank()) {
            testOk = false
            testResult = "请填写网盘服务地址或媒体链接"
            return null
        }
        val cleanName = name.trim().ifBlank {
            runCatching { java.net.URL(cleanUrl).host }.getOrDefault("").ifBlank { mountType.shortLabel }
        }
        return CloudMount(
            id = editing?.id ?: "cloud_${System.currentTimeMillis()}",
            name = cleanName,
            type = mountType,
            url = cleanUrl,
            username = username.trim(),
            password = password,
            extraHeaders = extraHeaders.trim(),
            createdAtSec = editing?.createdAtSec ?: (System.currentTimeMillis() / 1000L),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xBA05070B))
            .clickable(onClick = onDismiss)
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(26.dp)
        Column(
            modifier = Modifier
                .width(780.dp)
                .clip(shape)
                .background(NasColors.consoleGradient, shape)
                .border(1.dp, NasColors.specularRimBrush, shape)
                .clickable(enabled = false) {}
                .padding(26.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (editing == null) "挂载网盘链接 / 在线片源" else "编辑网盘挂载",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = mountType.desc,
                        color = NasColors.muted,
                        fontSize = 13.sp,
                    )
                }
                NasTextPill("关闭", onClick = onDismiss, height = 42.dp, minWidth = 68.dp, fontSize = 14.sp)
            }

            // Protocol type switcher
            NasSegmentedBar(
                options = CloudMountType.entries,
                selected = mountType,
                labelOf = { it.label },
                onSelect = {
                    mountType = it
                    testResult = null
                    testOk = null
                },
                height = 46.dp,
                itemMinWidth = 170.dp,
                fontSize = 14.sp,
                activeTint = NasColors.accentLight,
                modifier = Modifier.fillMaxWidth(),
            )

            // Quick template chips for popular cloud drives
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (mountType) {
                    CloudMountType.WEBDAV -> {
                        NasTextPill(
                            text = "坚果云模板",
                            onClick = {
                                if (name.isBlank()) name = "坚果云"
                                url = "https://dav.jianguoyun.com/dav/"
                            },
                            height = 36.dp,
                            fontSize = 12.sp,
                        )
                        NasTextPill(
                            text = "AList WebDAV 模板",
                            onClick = {
                                if (name.isBlank()) name = "AList WebDAV"
                                url = "http://192.168.1.100:5244/dav"
                            },
                            height = 36.dp,
                            fontSize = 12.sp,
                        )
                        NasTextPill(
                            text = "飞牛 / 群晖 WebDAV",
                            onClick = {
                                if (name.isBlank()) name = "NAS WebDAV"
                                url = "http://192.168.1.100:5005/"
                            },
                            height = 36.dp,
                            fontSize = 12.sp,
                        )
                    }
                    CloudMountType.ALIST -> {
                        NasTextPill(
                            text = "局域网 AList/OpenList (5244)",
                            onClick = {
                                if (name.isBlank()) name = "我的 AList 网盘"
                                url = "http://192.168.1.100:5244"
                            },
                            height = 36.dp,
                            fontSize = 12.sp,
                        )
                        NasTextPill(
                            text = "子目录示例 (/阿里云盘)",
                            onClick = {
                                if (url.isBlank()) url = "http://192.168.1.100:5244/阿里云盘"
                            },
                            height = 36.dp,
                            fontSize = 12.sp,
                        )
                    }
                    CloudMountType.DIRECT_LINK -> {
                        Text(
                            text = "支持粘贴 MP4/MKV/M3U8/MPD/JPG 直链、M3U 片单或 HTTP 目录索引地址",
                            color = NasColors.textSoft,
                            fontSize = 12.5.sp,
                        )
                    }
                }
            }

            // Display Name + URL
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.width(210.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("名称", color = NasColors.textSoft, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    TextField(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = { Text("如：夸克网盘 / VR片单", color = NasColors.muted, fontSize = 14.sp) },
                        singleLine = true,
                        cornerRadius = 12.dp,
                        colors = nasTextFieldColors(),
                        textStyle = TextStyle(color = NasColors.text, fontSize = 14.5.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = when (mountType) {
                            CloudMountType.WEBDAV -> "WebDAV 地址 (http:// 或 https://)"
                            CloudMountType.ALIST -> "AList / OpenList 站点地址（可带子路径）"
                            CloudMountType.DIRECT_LINK -> "视频 / 图片直链、M3U 片单或目录链接"
                        },
                        color = NasColors.textSoft,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    TextField(
                        value = url,
                        onValueChange = {
                            url = it
                            testResult = null
                        },
                        placeholder = {
                            Text(
                                text = when (mountType) {
                                    CloudMountType.WEBDAV -> "https://dav.example.com/dav/"
                                    CloudMountType.ALIST -> "https://alist.example.com 或 http://192.168.1.100:5244"
                                    CloudMountType.DIRECT_LINK -> "https://example.com/vr180_sbs.mp4 或 playlist.m3u"
                                },
                                color = NasColors.muted,
                                fontSize = 14.sp,
                            )
                        },
                        singleLine = true,
                        cornerRadius = 12.dp,
                        colors = nasTextFieldColors(),
                        textStyle = TextStyle(color = NasColors.text, fontSize = 14.5.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Optional auth row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (mountType == CloudMountType.ALIST) "用户名（游客/公开目录可留空）" else "用户名（可选）",
                        color = NasColors.textSoft,
                        fontSize = 13.5.sp,
                    )
                    TextField(
                        value = username,
                        onValueChange = { username = it },
                        placeholder = { Text("留空表示匿名访问", color = NasColors.muted, fontSize = 14.sp) },
                        singleLine = true,
                        cornerRadius = 12.dp,
                        colors = nasTextFieldColors(),
                        textStyle = TextStyle(color = NasColors.text, fontSize = 14.5.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (mountType == CloudMountType.ALIST) "登录密码 / 目录访问密码" else "密码 / 应用专用密码（可选）",
                            color = NasColors.textSoft,
                            fontSize = 13.5.sp,
                        )
                        NasTextPill(
                            text = if (showPassword) "隐藏" else "显示",
                            onClick = { showPassword = !showPassword },
                            height = 30.dp,
                            fontSize = 11.5.sp,
                        )
                    }
                    TextField(
                        value = password,
                        onValueChange = { password = it },
                        placeholder = { Text("可选", color = NasColors.muted, fontSize = 14.sp) },
                        singleLine = true,
                        cornerRadius = 12.dp,
                        colors = nasTextFieldColors(),
                        textStyle = TextStyle(color = NasColors.text, fontSize = 14.5.sp),
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Optional custom HTTP headers (Bearer token / Referer / Cookie)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("自定义请求头（可选，每行一条 Key: Value，如 Referer / Authorization / Cookie）", color = NasColors.muted, fontSize = 12.5.sp)
                TextField(
                    value = extraHeaders,
                    onValueChange = { extraHeaders = it },
                    placeholder = { Text("Referer: https://example.com", color = NasColors.muted, fontSize = 13.5.sp) },
                    singleLine = false,
                    maxLines = 2,
                    cornerRadius = 12.dp,
                    colors = nasTextFieldColors(),
                    textStyle = TextStyle(color = NasColors.text, fontSize = 13.5.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Status / test feedback
            testResult?.let { msg ->
                val tint = when (testOk) {
                    true -> NasColors.ok
                    false -> NasColors.danger
                    null -> NasColors.warn
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(tint.copy(alpha = 0.14f))
                        .border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    Text(msg, color = tint, fontSize = 13.5.sp)
                }
            }

            Spacer(Modifier.height(2.dp))

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NasTextPill(
                    text = if (testing) "测试中..." else "测试连接",
                    enabled = !testing,
                    onClick = {
                        val cand = buildCandidate() ?: return@NasTextPill
                        testing = true
                        testOk = null
                        testResult = "正在连接 ${cand.name} ..."
                        scope.launch {
                            val r = CloudDriveRepository.testMount(cand, NasAppStore.trustSelfSignedLan)
                            r.onSuccess { msg ->
                                testOk = true
                                testResult = msg
                            }.onFailure { err ->
                                testOk = false
                                testResult = "连接失败：${NasAppStore.friendlyNetworkError(err)}"
                            }
                            testing = false
                        }
                    },
                    height = 48.dp,
                    fontSize = 14.sp,
                )

                if (mountType == CloudMountType.DIRECT_LINK) {
                    NasTextPill(
                        text = "直接 3D 播放",
                        selected = true,
                        accent = NasColors.stereo,
                        onClick = {
                            val clean = CloudDriveRepository.normalizeHttpUrl(url)
                            if (clean.isBlank()) {
                                testOk = false
                                testResult = "请先粘贴媒体直链"
                                return@NasTextPill
                            }
                            val hdrs = CloudDriveRepository.parseExtraHeaders(extraHeaders)
                            onDismiss()
                            NasAppStore.playDirectLinkImmediately(
                                url = clean,
                                title = name.trim(),
                                headers = hdrs,
                                projection = VrProjectionMode.FLAT,
                                format = VideoInputFormat.MONO_2D,
                                openStage = false,
                            )
                        },
                        height = 48.dp,
                        fontSize = 14.sp,
                    )
                    NasTextPill(
                        text = "VR 180°",
                        accent = NasColors.accentLight,
                        onClick = {
                            val clean = CloudDriveRepository.normalizeHttpUrl(url)
                            if (clean.isBlank()) {
                                testOk = false
                                testResult = "请先粘贴 VR 媒体直链"
                                return@NasTextPill
                            }
                            val hdrs = CloudDriveRepository.parseExtraHeaders(extraHeaders)
                            onDismiss()
                            NasAppStore.playDirectLinkImmediately(
                                url = clean,
                                title = name.trim(),
                                headers = hdrs,
                                projection = VrProjectionMode.VR_180,
                                format = VideoInputFormat.NATIVE_SBS,
                                openStage = true,
                            )
                        },
                        height = 48.dp,
                        fontSize = 13.5.sp,
                    )
                    NasTextPill(
                        text = "VR 360°",
                        accent = NasColors.hdrGold,
                        onClick = {
                            val clean = CloudDriveRepository.normalizeHttpUrl(url)
                            if (clean.isBlank()) {
                                testOk = false
                                testResult = "请先粘贴 VR 媒体直链"
                                return@NasTextPill
                            }
                            val hdrs = CloudDriveRepository.parseExtraHeaders(extraHeaders)
                            onDismiss()
                            NasAppStore.playDirectLinkImmediately(
                                url = clean,
                                title = name.trim(),
                                headers = hdrs,
                                projection = VrProjectionMode.VR_360,
                                format = VideoInputFormat.MONO_2D,
                                openStage = true,
                            )
                        },
                        height = 48.dp,
                        fontSize = 13.5.sp,
                    )
                }

                Spacer(Modifier.weight(1f))

                NasPrimaryButton(
                    text = if (editing == null) "保存并挂载" else "保存修改",
                    onClick = {
                        val cand = buildCandidate() ?: return@NasPrimaryButton
                        NasAppStore.saveCloudMount(cand, openAfterSave = true)
                    },
                    height = 48.dp,
                    minWidth = 132.dp,
                    fontSize = 15.sp,
                )
            }
        }
    }
}
