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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.PcServerExportResult
import com.homenas.pico.data.PcServerPackageExporter
import com.homenas.pico.data.formatBytes
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasTechBadge
import com.homenas.pico.ui.theme.NasTextPill
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.launch

/**
 * Prominent PC server one-click deployment panel embedded directly beside [LoginView]
 * and also accessible anytime as a modal from [BrowserView].
 */
@Composable
fun PcServerDeployPanel(
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var lastExport by remember { mutableStateOf<PcServerExportResult?>(null) }
    var exportError by remember { mutableStateOf<String?>(null) }

    val cardShape = RoundedCornerShape(28.dp)
    Column(
        modifier = modifier
            .clip(cardShape)
            .background(
                Brush.verticalGradient(listOf(Color(0xF5192335), Color(0xF7101622))),
                cardShape,
            )
            .border(1.dp, NasColors.accentBorder, cardShape)
            .padding(horizontal = 32.dp, vertical = 28.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NasTechBadge(text = "内置安装包 · 零依赖", tint = NasColors.hdrGold, filled = true)
                    NasTechBadge(text = "Win / Mac / Linux", tint = NasColors.accentLight)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "电脑端 3 步一键部署",
                    color = NasColors.text,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "无需安装 Python 或复杂配置，解压双击即自动开放 8080 端口",
                    color = NasColors.muted,
                    fontSize = 13.5.sp,
                )
            }
            if (onClose != null) {
                NasTextPill(
                    text = "关闭",
                    onClick = onClose,
                    height = 42.dp,
                    fontSize = 14.sp,
                )
            }
        }

        DeployStepRow(
            step = "1",
            title = "保存安装包到头显本地 Download",
            detail = "点击下方按钮将内置的 HomeNAS-PC-Server.zip（约 20 KB）导出到头显「下载 / Download」目录。",
            accent = NasColors.accentLight,
        )
        DeployStepRow(
            step = "2",
            title = "传到电脑并解压",
            detail = "用 USB 数据线连接电脑拷贝，或通过头显内 QQ / 微信 / PICO 互联把压缩包发到电脑并解压到任意文件夹。",
            accent = NasColors.stereoLight,
        )
        DeployStepRow(
            step = "3",
            title = "双击一键启动并放行 8080 端口",
            detail = "Windows 直接双击「双击一键启动_HomeNAS.bat」（弹窗点“是”自动放行防火墙 8080 端口）；macOS / Linux 运行 macOS_Linux一键启动.sh。",
            accent = NasColors.hdrGold,
        )
        DeployStepRow(
            step = "4",
            title = "填入地址与 6 位随机密码即可观影",
            detail = "确保电脑与 PICO 在同一局域网 Wi-Fi 下，把电脑窗口显示的 http://192.168.x.x:8080 和随机密码填到左侧登录。",
            accent = NasColors.ok,
        )

        Spacer(Modifier.height(2.dp))

        NasPrimaryButton(
            text = when {
                exporting -> "正在保存到 Download..."
                lastExport != null -> "再次保存到头显 Download"
                else -> "一键保存电脑端安装包到 Download"
            },
            onClick = {
                if (exporting) return@NasPrimaryButton
                exporting = true
                exportError = null
                scope.launch {
                    PcServerPackageExporter.exportToDownloads(context)
                        .onSuccess { res ->
                            lastExport = res
                            NasAppStore.showToast("已保存至 ${res.displayPath}，可通过数据线或 QQ/微信传到电脑")
                        }
                        .onFailure { e ->
                            exportError = e.message ?: "导出失败"
                            NasAppStore.showToast("导出失败：${exportError}")
                        }
                    exporting = false
                }
            },
            enabled = !exporting,
            modifier = Modifier.fillMaxWidth(),
            height = 54.dp,
            fontSize = 16.sp,
        )

        lastExport?.let { res ->
            val okShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(okShape)
                    .background(Color(0x2635D49A), okShape)
                    .border(1.dp, NasColors.ok.copy(alpha = 0.55f), okShape)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "已导出成功 (${formatBytes(res.bytesWritten)})",
                    color = NasColors.ok,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "保存位置：${res.displayPath}",
                    color = NasColors.text,
                    fontSize = 13.5.sp,
                )
                Text(
                    text = "现在打开头显「文件管理 → 下载」即可通过 USB / QQ / 微信传到电脑，解压后双击「双击一键启动_HomeNAS.bat」。",
                    color = NasColors.textSoft,
                    fontSize = 12.5.sp,
                )
            }
        }

        exportError?.let { err ->
            val errShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(errShape)
                    .background(NasColors.dangerSoft, errShape)
                    .border(1.dp, NasColors.danger.copy(alpha = 0.5f), errShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text("导出失败：$err", color = NasColors.danger, fontSize = 13.5.sp)
            }
        }

        Text(
            text = "安全承诺：电脑端仅在局域网只读共享，密码在您电脑首次启动时随机生成，不经任何云端服务器。",
            color = NasColors.muted.copy(alpha = 0.85f),
            fontSize = 12.5.sp,
        )
    }
}

@Composable
private fun DeployStepRow(
    step: String,
    title: String,
    detail: String,
    accent: Color,
) {
    val rowShape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(Color(0x14FFFFFF), rowShape)
            .border(1.dp, Color(0x1EFFFFFF), rowShape)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.22f))
                .border(1.dp, accent.copy(alpha = 0.65f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(step, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = NasColors.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = NasColors.textSoft, fontSize = 12.8.sp)
        }
    }
}

@Composable
fun PcServerDeployModal(onDismiss: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xBF050810))
            .clickable(onClick = onDismiss)
            .padding(36.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(660.dp)
                .clickable(enabled = false, onClick = {}),
        ) {
            PcServerDeployPanel(
                modifier = Modifier.fillMaxWidth(),
                onClose = onDismiss,
            )
        }
    }
}
