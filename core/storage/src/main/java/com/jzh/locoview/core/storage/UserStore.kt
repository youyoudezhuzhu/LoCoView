package com.jzh.locoview.core.storage

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jzh.locoview.core.model.DanmakuArea
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.userDataStore by preferencesDataStore(name = "locoview_user")

/**
 * 本地用户资料与偏好。
 *
 * 为什么用 DataStore 而不是 SharedPreferences：
 * - 读写异步、不阻塞主线程；Compose 里直接 `collectAsState`；
 * - 有事务语义，写坏的概率低（SharedPreferences 有 apply 丢失的历史问题）。
 *
 * 注意：**这里不存任何敏感信息**（无密码、无令牌）。
 */
class UserStore(private val context: Context) {

    private object Keys {
        val USER_ID = stringPreferencesKey("user_id")
        val NICKNAME = stringPreferencesKey("nickname")
        val AVATAR = stringPreferencesKey("avatar")
        val DISPLAY_MODE = stringPreferencesKey("display_mode")
        val DANMAKU_FONT = intPreferencesKey("danmaku_font")
        val DANMAKU_OPACITY = intPreferencesKey("danmaku_opacity")
        val DANMAKU_SPEED = intPreferencesKey("danmaku_speed")
        val DANMAKU_DENSITY = intPreferencesKey("danmaku_density_pct")
        val DANMAKU_AREA = stringPreferencesKey("danmaku_area")
        val DANMAKU_NICK = booleanPreferencesKey("danmaku_nick")
        val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val SYNC_MODE = stringPreferencesKey("sync_mode")
        val RECENT_IP = stringPreferencesKey("recent_ip")
    }

    /** 首次启动时生成身份；之后只读。 */
    suspend fun ensureProfile(): UserProfile {
        val prefs = context.userDataStore.data.first()
        val idRaw = prefs[Keys.USER_ID]
        if (idRaw.isNullOrBlank()) {
            val fresh = UserProfile.default()
            context.userDataStore.edit { it.writeProfile(fresh) }
            return fresh
        }
        val nickname = prefs[Keys.NICKNAME] ?: "观众"
        val avatar = prefs[Keys.AVATAR] ?: "🐼"
        return UserProfile(UserId(idRaw), nickname, avatar)
    }

    suspend fun saveProfile(profile: UserProfile) {
        context.userDataStore.edit { it.writeProfile(profile) }
    }

    val displayMode: Flow<MessageDisplayMode> =
        context.userDataStore.data.map { prefs ->
            runCatching { MessageDisplayMode.valueOf(prefs[Keys.DISPLAY_MODE] ?: "LIVE") }
                .getOrDefault(MessageDisplayMode.LIVE)
        }

    suspend fun setDisplayMode(mode: MessageDisplayMode) {
        context.userDataStore.edit { it[Keys.DISPLAY_MODE] = mode.name }
    }

    val danmaku: Flow<DanmakuSettings> = context.userDataStore.data.map { prefs ->
        val d = DanmakuSettings()
        DanmakuSettings(
            fontSizeSp = prefs[Keys.DANMAKU_FONT] ?: d.fontSizeSp,
            opacityPercent = prefs[Keys.DANMAKU_OPACITY] ?: d.opacityPercent,
            speedPxPerSec = prefs[Keys.DANMAKU_SPEED] ?: d.speedPxPerSec,
            density = (prefs[Keys.DANMAKU_DENSITY] ?: (d.density * 100).toInt()) / 100f,
            area = runCatching { DanmakuArea.valueOf(prefs[Keys.DANMAKU_AREA] ?: "MIDDLE_HALF") }
                .getOrDefault(DanmakuArea.MIDDLE_HALF),
            showNickname = prefs[Keys.DANMAKU_NICK] ?: d.showNickname,
        )
    }

    suspend fun setDanmaku(settings: DanmakuSettings) {
        context.userDataStore.edit {
            it[Keys.DANMAKU_FONT] = settings.fontSizeSp
            it[Keys.DANMAKU_OPACITY] = settings.opacityPercent
            it[Keys.DANMAKU_SPEED] = settings.speedPxPerSec
            it[Keys.DANMAKU_DENSITY] = (settings.density * 100).toInt()
            it[Keys.DANMAKU_AREA] = settings.area.name
            it[Keys.DANMAKU_NICK] = settings.showNickname
        }
    }

    /** 上次使用的画质档（"AUTO"/"720P30"/"1080P30"/"1080P60"/"1440P60"/"CUSTOM"）。 */
    val defaultQuality: Flow<String> =
        context.userDataStore.data.map { it[Keys.DEFAULT_QUALITY] ?: "1080P60" }

    suspend fun setDefaultQuality(value: String) {
        context.userDataStore.edit { it[Keys.DEFAULT_QUALITY] = value }
    }

    val syncMode: Flow<String> =
        context.userDataStore.data.map { it[Keys.SYNC_MODE] ?: "SYNC" }

    suspend fun setSyncMode(value: String) {
        context.userDataStore.edit { it[Keys.SYNC_MODE] = value }
    }

    suspend fun rememberIp(ip: String) {
        context.userDataStore.edit { it[Keys.RECENT_IP] = ip }
    }

    suspend fun recentIp(): String? = context.userDataStore.data.first()[Keys.RECENT_IP]

    private fun androidx.datastore.preferences.core.MutablePreferences.writeProfile(p: UserProfile) {
        this[Keys.USER_ID] = p.id.value
        this[Keys.NICKNAME] = p.nickname
        this[Keys.AVATAR] = p.avatar
    }
}
