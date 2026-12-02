package com.jzh.locoview.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.jzh.locoview.core.model.ChatMessage

/**
 * 共享屏幕时的聊天悬浮窗。
 *
 * 浏览器观众发来的弹幕/聊天只走数据通道，手机端如果切到别的应用播放视频
 * 就看不到。这里用 `TYPE_APPLICATION_OVERLAY` 把最近几条消息浮在屏幕上；
 * 权限由用户在系统设置里手动授予，不依赖无障碍服务，也不读取其他应用内容。
 *
 * 只在「自己正在共享」且设置开关打开时显示；Activity 销毁或停止共享时移除。
 */
class ChatOverlay(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var messagesBox: LinearLayout? = null
    private var lastKey = ""

    fun update(visible: Boolean, messages: List<ChatMessage>) {
        if (!visible || messages.isEmpty() || !Settings.canDrawOverlays(appContext)) {
            hide()
            return
        }
        val recent = messages.takeLast(3)
        val key = recent.joinToString("|") { it.id }
        if (key == lastKey && root != null) return
        lastKey = key
        val container = ensureView() ?: return
        val box = messagesBox ?: return
        box.removeAllViews()
        recent.forEach { message ->
            box.addView(TextView(appContext).apply {
                text = buildString {
                    if (message.senderAvatar.isNotBlank()) append(message.senderAvatar).append(' ')
                    append(message.senderNickname).append("：").append(message.text)
                }
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.15f)
                setPadding(0, dp(2), 0, dp(2))
            })
        }
        container.visibility = android.view.View.VISIBLE
    }

    fun hide() {
        lastKey = ""
        val view = root ?: return
        root = null
        messagesBox = null
        runCatching { windowManager?.removeView(view) }
    }

    private fun ensureView(): LinearLayout? {
        root?.let { return it }
        val wm = windowManager ?: return null
        if (!Settings.canDrawOverlays(appContext)) return null
        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor("#E6171A20".toColorInt())
                setStroke(dp(1), "#33FFFFFF".toColorInt())
            }
        }
        val title = TextView(appContext).apply {
            text = "聊天 · 浏览器观众"
            setTextColor("#F2C078".toColorInt())
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(3))
        }
        val box = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(title)
        container.addView(box)
        val width = (appContext.resources.displayMetrics.widthPixels - dp(48))
            .coerceIn(dp(220), dp(380))
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(56)
        }
        return runCatching {
            wm.addView(container, params)
            root = container
            messagesBox = box
            container
        }.getOrNull()
    }

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()
}
