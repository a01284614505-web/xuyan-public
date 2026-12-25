package me.rerere.rikkahub.utils

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

/**
 * 续言面向中文用户，界面固定简体中文，不跟随系统语言。
 *
 * 系统语言是英文等未覆盖的语言时，资源会落到 values/，界面上就是英文。
 * 所有 Activity 和 Application 的 baseContext 都要经过这里，否则
 * 提示、通知渠道、安全模式页会单独变成英文。
 *
 * 同时设置 [Locale.getDefault]，让日期、数字按中文习惯格式化：
 * 系统是 en-US 时默认会显示 "Nov 27, 2026"，中文习惯是 "2026年11月27日"。
 */
object AppLocale {
    private val TARGET: Locale = Locale.SIMPLIFIED_CHINESE

    fun wrap(base: Context): Context {
        Locale.setDefault(TARGET)
        val config = Configuration(base.resources.configuration)
        config.setLocale(TARGET)
        config.setLocales(LocaleList(TARGET))
        return base.createConfigurationContext(config)
    }
}
