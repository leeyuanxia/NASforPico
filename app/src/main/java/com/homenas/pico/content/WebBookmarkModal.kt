package com.homenas.pico.content

import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.WebBookmark
import com.homenas.pico.spatial.WebLiveSession
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasTextPill
import com.homenas.pico.ui.theme.nasTextFieldColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

private val QUICK_BOOKMARK_TAGS = listOf("影视", "短剧", "动漫", "VR", "直播", "常用")

/**
 * Obsidian Glass modal for adding or editing a Spatial Web Browser bookmark.
 * Pre-populates with the currently open webpage when creating a new bookmark, with 1-tap clear.
 */
@Composable
fun WebBookmarkModal(
    editing: WebBookmark?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val localView = LocalView.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val initialTitle = remember(editing?.id) {
        editing?.title ?: WebLiveSession.currentTitle
            .replace("_哔哩哔哩_bilibili", "")
            .replace("| 在线免费观看 | 红果短剧", "")
            .replace("_高清免费观看_红果短剧", "")
            .trim()
            .take(24)
    }
    val initialUrl = remember(editing?.id) {
        editing?.url ?: WebLiveSession.currentUrl.ifBlank { NasAppStore.webCurrentUrl }
    }

    var titleInput by remember(editing?.id) { mutableStateOf(initialTitle) }
    var urlInput by remember(editing?.id) { mutableStateOf(initialUrl) }
    var tagInput by remember(editing?.id) { mutableStateOf(editing?.tag ?: "收藏") }

    fun hideIme() {
        runCatching { focusManager.clearFocus(force = true) }
        runCatching { keyboardController?.hide() }
        runCatching {
            val imm = context.getSystemService(InputMethodManager::class.java)
            imm?.hideSoftInputFromWindow(localView.windowToken, 0)
        }
    }

    fun submit() {
        hideIme()
        NasAppStore.saveWebBookmark(
            rawTitle = titleInput,
            rawUrl = urlInput,
            rawTag = tagInput,
            editId = editing?.id,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xAD05070C))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                hideIme()
                onDismiss()
            },
        contentAlignment = Alignment.Center,
    ) {
        val cardShape = RoundedCornerShape(24.dp)
        Column(
            modifier = Modifier
                .widthIn(min = 520.dp, max = 640.dp)
                .clip(cardShape)
                .background(NasColors.consoleGradient, cardShape)
                .border(1.dp, NasColors.specularRimBrush, cardShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (editing == null) "添加浏览器书签" else "编辑浏览器书签",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "保存常用影视、短剧或 VR 网站，侧边栏一键直达",
                        color = NasColors.muted,
                        fontSize = 12.5.sp,
                    )
                }
                if (editing == null && (titleInput.isNotBlank() || urlInput.isNotBlank())) {
                    NasTextPill(
                        text = "清空重填",
                        onClick = {
                            titleInput = ""
                            urlInput = ""
                            tagInput = ""
                        },
                        height = 38.dp,
                        fontSize = 12.5.sp,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("书签名称", color = NasColors.textSoft, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                TextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("例如：哔哩哔哩 / 影视站 / VR 视频站", color = NasColors.muted, fontSize = 14.sp) },
                    singleLine = true,
                    cornerRadius = 14.dp,
                    colors = nasTextFieldColors(),
                    textStyle = TextStyle(color = NasColors.text, fontSize = 14.5.sp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("网站地址 (URL)", color = NasColors.textSoft, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                TextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://example.com", color = NasColors.muted, fontSize = 14.sp) },
                    singleLine = true,
                    cornerRadius = 14.dp,
                    colors = nasTextFieldColors(),
                    textStyle = TextStyle(color = NasColors.text, fontSize = 14.5.sp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("快捷标签（可选）", color = NasColors.textSoft, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QUICK_BOOKMARK_TAGS.forEach { preset ->
                        NasTextPill(
                            text = preset,
                            selected = tagInput == preset,
                            accent = NasColors.accentLight,
                            onClick = { tagInput = if (tagInput == preset) "" else preset },
                            height = 36.dp,
                            minWidth = 58.dp,
                            fontSize = 12.5.sp,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (editing != null) {
                    NasTextPill(
                        text = "删除书签",
                        accent = NasColors.danger,
                        onClick = {
                            hideIme()
                            NasAppStore.deleteWebBookmark(editing.id)
                            onDismiss()
                        },
                        height = 44.dp,
                        fontSize = 13.5.sp,
                    )
                }
                NasTextPill(
                    text = "取消",
                    onClick = {
                        hideIme()
                        onDismiss()
                    },
                    height = 44.dp,
                    minWidth = 82.dp,
                    fontSize = 13.5.sp,
                )
                NasPrimaryButton(
                    text = if (editing == null) "保存书签" else "更新书签",
                    stereoAccent = true,
                    enabled = urlInput.trim().isNotEmpty(),
                    onClick = { submit() },
                    height = 44.dp,
                    minWidth = 116.dp,
                    fontSize = 14.sp,
                )
            }
        }
    }
}
