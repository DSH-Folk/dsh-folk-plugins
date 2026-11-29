package io.github.dshfolk.desktoppet

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 点宠直聊弹窗：1:1 复刻原版 .dsh-pet-chat（client.js:123-134）。
 *
 * ## 原版的尺寸与配色
 *
 * - 面板：宽 248px、白底、圆角 14、阴影 0 10px 34px rgba(0,0,0,.3)、
 *   入场动画 dsh-pet-pop2（0.18s ease-out，y 8→0，scale .96→1）
 * - 头部：#f7f8fa 底、内边距 8px 12px、下边框 #eceef2、字号 13、粗体、#333
 * - 正文区：内边距 8px 10px、最大高 170px、可滚动、间距 6px
 * - 气泡：最大宽 85%、内边距 6px 10px、圆角 12；用户侧 #4f6ef7 白字、
 *   右下角 4px；AI 侧 #f1f3f6 深灰字、左下角 4px
 * - 输入区：上边框 #eceef2、内边距 8、输入框圆角 999 + 边框 #e2e6ee、
 *   发送按钮 #4f6ef7 白字圆角 999
 * - 空态：AI 侧一条"想和我说什么呀？"；发送中：AI 侧一条"…正在想…"
 *
 * ## 为什么不用 Material3 的 TextField
 *
 * TextField 自带 56dp 的最小高度、浮动 label 与底部指示线，和"圆角 999 的
 * 单行胶囊"完全是两种东西；用 [BasicTextField] 自己画边框更接近原版，
 * 也省掉一层 Material 主题依赖。
 */
@Composable
internal fun PetChatPanel(
    name: String,
    messages: List<PetChatMessage>,
    busy: Boolean,
    onSend: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 每次打开面板重播一次 pop2 入场动画。
    val progress = rememberPopupProgress("chat")
    val f = petAnimFrame(PetAnim.POP2, progress)
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // 新消息进来后滚到底：不滚的话用户永远看着最早那句话。
    LaunchedEffect(messages.size, busy) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(
        modifier
            .width(248.dp)
            .shadow(17.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .graphicsLayer {
                alpha = f.alphaMul
                scaleX = f.scaleX
                scaleY = f.scaleY
                translationY = f.offsetYDp.dp.toPx()
            },
    ) {
        // ── 头部 ──
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFFF7F8FA))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("和 " + name + " 聊天", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF333333))
            Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClose).padding(horizontal = 4.dp)) {
                Text("×", fontSize = 15.sp, color = Color(0xFF999999))
            }
        }

        // ── 正文 ──
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 170.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (messages.isEmpty()) {
                item { ChatBubble(fromUser = false, text = "想和我说什么呀？") }
            }
            items(messages) { m -> ChatBubble(fromUser = m.fromUser, text = m.text) }
            if (busy) {
                item { ChatBubble(fromUser = false, text = "…正在想…") }
            }
        }

        // ── 输入区 ──
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFFF7F8FA))
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                if (draft.isEmpty()) {
                    Text("和" + name + "说句话…", fontSize = 13.sp, color = Color(0xFFAAB2C0))
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, color = Color(0xFF333333)),
                    cursorBrush = SolidColor(Color(0xFF4F6EF7)),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val enabled = draft.isNotBlank() && !busy
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF4F6EF7).copy(alpha = if (enabled) 1f else 0.5f))
                    .clickable(enabled = enabled) {
                        onSend(draft)
                        draft = ""
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("发送", fontSize = 13.sp, color = Color.White)
            }
        }
    }
}

@Composable
private fun ChatBubble(fromUser: Boolean, text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (fromUser) Arrangement.End else Arrangement.Start) {
        Box(
            Modifier
                .widthIn(max = 210.dp)
                .clip(
                    RoundedCornerShape(
                        topStart = 12.dp,
                        topEnd = 12.dp,
                        bottomStart = if (fromUser) 12.dp else 4.dp,
                        bottomEnd = if (fromUser) 4.dp else 12.dp,
                    ),
                )
                .background(if (fromUser) Color(0xFF4F6EF7) else Color(0xFFF1F3F6))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = text,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = if (fromUser) Color.White else Color(0xFF333333),
            )
        }
    }
}

// 气泡最大宽 210dp：原版是 max-width:85%，面板 248px → 约 211dp。
// 用固定上限而不是真的取父宽度的 85% —— 面板宽度本来就是常量，
// 换算出来的差值不到 1dp，却要多引一个 BoxWithConstraints。
