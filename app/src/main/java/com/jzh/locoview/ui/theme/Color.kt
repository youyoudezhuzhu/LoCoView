package com.jzh.locoview.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * LoCoView 色板。
 *
 * 设计取向：影院暗场（深墨 + 暖光），浅色模式是"放映厅午后"的纸感米白。
 * 强调色只用于主操作、实时状态和少量图标，不铺大面积渐变。
 */
object LcPalette {
    // 深色
    val Ink = Color(0xFF0C0E12)
    val InkRaised = Color(0xFF15181E)
    val InkCard = Color(0xFF1B1F27)
    val InkHigh = Color(0xFF242A34)
    val InkHighest = Color(0xFF2E3540)
    val OnInk = Color(0xFFF3F0E9)
    val OnInkMuted = Color(0xFFA8AFBA)
    val OnInkFaint = Color(0xFF737C89)
    val OutlineDark = Color(0xFF343B47)
    val HairlineDark = Color(0xFF252B35)

    // 暖光强调
    val Amber = Color(0xFFFFB45C)
    val AmberPressed = Color(0xFFE89A3E)
    val AmberContainer = Color(0xFF3B2912)
    val OnAmberContainer = Color(0xFFFFE2BB)
    val OnAmber = Color(0xFF2B1802)

    // 同步 / 在线
    val Mint = Color(0xFF79D7C6)
    val MintContainer = Color(0xFF10312C)
    val OnMint = Color(0xFF00201B)
    val OnMintContainer = Color(0xFFB6F2E7)

    // 直播 / 危险
    val Coral = Color(0xFFFF7D73)
    val CoralContainer = Color(0xFF3D1514)
    val OnCoral = Color(0xFF3A0603)
    val OnCoralContainer = Color(0xFFFFD9D5)

    // 浅色
    val Paper = Color(0xFFF7F3EA)
    val PaperSurface = Color(0xFFFFFDF8)
    val PaperCard = Color(0xFFF0EBE0)
    val PaperHigh = Color(0xFFE7E0D3)
    val OnPaper = Color(0xFF1A1C20)
    val OnPaperMuted = Color(0xFF5A606A)
    val OutlineLight = Color(0xFFD8D0C1)
    val HairlineLight = Color(0xFFE7E0D4)
    val AmberDeep = Color(0xFF9A5B00)
    val AmberDeepContainer = Color(0xFFFFE7C7)
    val OnAmberDeepContainer = Color(0xFF2E1A00)
    val MintDeep = Color(0xFF0E6A60)
    val MintDeepContainer = Color(0xFFC8F4EC)
    val OnMintDeepContainer = Color(0xFF00201B)
    val CoralDeep = Color(0xFFB3261E)
    val CoralDeepContainer = Color(0xFFFFDAD6)
    val OnCoralDeepContainer = Color(0xFF410E0B)
}

/** 播放器专用的覆盖层颜色（与 Material 体系分开，因为它们表示"画面上"的语义）。 */
object LcCinema {
    val ScrimTop = Color(0xCC000000)
    val ScrimBottom = Color(0xF2000000)
    val Chrome = Color(0x99101418)
    val LiveText = Color(0xFFFFB4AE)
    val DanmakuText = Color.White
    val DanmakuStroke = Color(0xCC000000)
}
