package com.mewbox.tv.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.MewSheetTextField
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.theme.MewBoxTheme

/**
 * 豆瓣想看 uid 设置底部抽屉：支持纯数字 uid 或个人主页链接（自动提取 people 段）。
 * 校验不通过时留在抽屉内提示，onSave 只会收到归一化后的合法 uid（空串代表清除）。
 */
@Composable
fun DoubanDialog(
    initialUid: String,
    onSave: (uid: String) -> Unit,
    onDismiss: () -> Unit,
    title: String = "豆瓣想看",
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var uid by rememberSaveable(initialUid) { mutableStateOf(initialUid) }
    var errorText by rememberSaveable { mutableStateOf("") }
    val errorColor = MewBoxTheme.colors.errorText

    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        val dismiss = LocalMewOverlayDismiss.current ?: onDismiss
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .padding(horizontal = OverlayTokens.Padding)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )

            Spacer(Modifier.height(14.dp))

            MewSheetTextField(
                label = "豆瓣个人 uid",
                value = uid,
                onValueChange = {
                    uid = it
                    errorText = ""
                },
                placeholder = "纯数字 uid 或个人主页链接",
                isError = errorText.isNotEmpty(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                ),
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text = "电脑登录豆瓣 → 个人主页，地址栏 people/ 后面的数字即 uid；留空保存可清除。",
                fontSize = 12.sp,
                color = OverlayTokens.TextSecondary,
                lineHeight = 17.sp,
            )

            if (errorText.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = errorText,
                    fontSize = 12.sp,
                    color = errorColor,
                )
            }

            Spacer(Modifier.height(18.dp))

            MewSheetActionRow(
                confirmText = "确定",
                onConfirm = {
                    val normalized = SettingsRepository.normalizeDoubanUid(uid)
                    if (normalized == null) {
                        errorText = "无法识别，请输入纯数字 uid 或个人主页链接"
                    } else {
                        onSave(normalized)
                    }
                },
                onCancel = dismiss,
                modifier = Modifier.padding(bottom = 16.dp),
            )
        }
    }
}
