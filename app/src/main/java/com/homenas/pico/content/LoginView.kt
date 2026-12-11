package com.homenas.pico.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.NasConfigStore
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.NasCubeLogo
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasTextPill
import com.homenas.pico.ui.theme.nasTextFieldColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

@Composable
fun LoginView() {
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val cardShape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF172236), Color(0xFF0A0D13)),
                    radius = 1200f,
                )
            )
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (NasAppStore.isCheckingAuth) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(NasColors.accentGradient),
                    contentAlignment = Alignment.Center,
                ) {
                    NasCubeLogo(size = 40.dp)
                }
                Text("正在恢复 HomeNAS 会话...", color = NasColors.text, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                Text(NasAppStore.serverUrl, color = NasColors.muted, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                NasTextPill(
                    text = "先浏览头显本地文件",
                    onClick = { NasAppStore.openLocalModeFromLogin() },
                    height = 48.dp,
                    fontSize = 15.sp,
                )
            }
            return@Box
        }

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Column(
            modifier = Modifier
                .width(580.dp)
                .clip(cardShape)
                .background(
                    Brush.verticalGradient(listOf(Color(0xF51A2230), Color(0xF711161F))),
                    cardShape,
                )
                .border(1.dp, NasColors.glassRim, cardShape)
                .padding(horizontal = 36.dp, vertical = 28.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(NasColors.accentGradient),
                contentAlignment = Alignment.Center,
            ) {
                NasCubeLogo(size = 38.dp)
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "HomeNAS 空间影院",
                color = NasColors.text,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "直连电脑局域网 · 网盘挂载 · VR 180°/360° & 3D 浏览器",
                color = NasColors.muted,
                fontSize = 14.5.sp,
            )

            Spacer(Modifier.height(24.dp))

            // Server URL
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("NAS 服务地址", color = NasColors.textSoft, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    NasTextPill(
                        text = "测试连接",
                        onClick = { NasAppStore.testConnection() },
                        height = 44.dp,
                        fontSize = 14.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                TextField(
                    value = NasAppStore.serverUrl,
                    onValueChange = { NasAppStore.updateServerUrl(it) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("http://192.168.1.100:8080", color = NasColors.muted, fontSize = 16.sp) },
                    singleLine = true,
                    cornerRadius = 14.dp,
                    colors = nasTextFieldColors(),
                    textStyle = TextStyle(color = NasColors.text, fontSize = 16.sp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NasConfigStore.PRESET_URLS.forEach { (label, url) ->
                        val active = NasAppStore.serverUrl.trim().trimEnd('/').equals(url, ignoreCase = true)
                        NasTextPill(
                            text = label,
                            selected = active,
                            onClick = { NasAppStore.updateServerUrl(url) },
                            height = 46.dp,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                NasAppStore.pingStatus?.let { status ->
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val dotColor = when (NasAppStore.pingOk) {
                            true -> NasColors.ok
                            false -> NasColors.danger
                            null -> NasColors.warn
                        }
                        Box(Modifier.size(9.dp).clip(CircleShape).background(dotColor))
                        Text(status, color = dotColor, fontSize = 14.sp, maxLines = 2)
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Password
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("访问密码", color = NasColors.textSoft, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    NasTextPill(
                        text = if (showPassword) "隐藏密码" else "显示密码",
                        onClick = { showPassword = !showPassword },
                        height = 44.dp,
                        fontSize = 14.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                TextField(
                    value = password,
                    onValueChange = {
                        password = it
                        NasAppStore.loginError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("输入 HomeNAS 登录密码", color = NasColors.muted, fontSize = 16.sp) },
                    singleLine = true,
                    cornerRadius = 14.dp,
                    colors = nasTextFieldColors(),
                    textStyle = TextStyle(color = NasColors.text, fontSize = 16.sp),
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    isError = NasAppStore.loginError != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (!NasAppStore.isLoggingIn) NasAppStore.login(password) },
                    ),
                )
            }

            if (NasAppStore.serverUrl.startsWith("https://", ignoreCase = true)) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("信任局域网自签 HTTPS 证书", color = NasColors.muted, fontSize = 14.sp)
                    NasTextPill(
                        text = if (NasAppStore.trustSelfSignedLan) "已开启" else "已关闭",
                        selected = NasAppStore.trustSelfSignedLan,
                        onClick = { NasAppStore.updateTrustSelfSigned(!NasAppStore.trustSelfSignedLan) },
                        height = 44.dp,
                        fontSize = 14.sp,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            NasPrimaryButton(
                text = if (NasAppStore.isLoggingIn) "正在登录..." else "进入 HomeNAS",
                onClick = { NasAppStore.login(password) },
                enabled = !NasAppStore.isLoggingIn,
                modifier = Modifier.fillMaxWidth(),
                height = 58.dp,
                fontSize = 18.sp,
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NasTextPill(
                    text = "本机文件",
                    onClick = { NasAppStore.openLocalModeFromLogin() },
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                    fontSize = 14.5.sp,
                )
                NasTextPill(
                    text = "网盘挂载",
                    accent = NasColors.accentLight,
                    onClick = { NasAppStore.openCloudModeFromLogin() },
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                    fontSize = 14.5.sp,
                )
                NasTextPill(
                    text = "3D/VR 浏览器",
                    accent = NasColors.stereo,
                    onClick = { NasAppStore.openWebBrowserFromLogin() },
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                    fontSize = 14.5.sp,
                )
            }

            NasAppStore.loginError?.let { err ->
                Spacer(Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(NasColors.dangerSoft)
                        .border(1.dp, NasColors.danger.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(err, color = NasColors.danger, fontSize = 14.sp)
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "会话 Cookie 自动保存 30 天 · 数据全程仅在局域网内传输",
                color = NasColors.muted.copy(alpha = 0.82f),
                fontSize = 13.sp,
            )
        }

        // Prominent side-by-side PC Server 3-step one-click deployment & exporter card
        PcServerDeployPanel(
            modifier = Modifier.width(560.dp).fillMaxHeight(0.96f),
        )
        }
    }
}
