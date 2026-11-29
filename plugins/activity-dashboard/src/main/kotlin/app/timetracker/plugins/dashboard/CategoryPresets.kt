package app.timetracker.plugins.dashboard

import java.util.Locale

private val presets = mapOf(
    Category.STUDY to listOf("com.duolingo", "com.ichi2.anki", "org.khanacademy.android", "anki.exe"),
    Category.ENTERTAINMENT to listOf(
        "com.google.android.youtube", "tv.danmaku.bili", "com.netflix.mediaclient",
        "com.spotify.music", "com.valvesoftware.android.steam.community", "spotify.exe", "steam.exe",
    ),
    Category.SOCIAL to listOf(
        "com.tencent.mm", "com.tencent.mobileqq", "com.whatsapp", "org.telegram.messenger",
        "com.discord", "com.Slack", "wechat.exe", "qq.exe", "discord.exe", "slack.exe", "telegram.exe",
    ),
    Category.WORK to listOf(
        "com.microsoft.office.word", "com.microsoft.office.excel", "com.microsoft.office.powerpoint",
        "com.google.android.apps.docs.editors.docs", "com.google.android.apps.docs.editors.sheets",
        "winword.exe", "excel.exe", "powerpnt.exe", "code.exe",
    ),
    Category.UTILITIES to listOf(
        "com.google.android.calculator", "com.android.calculator2", "com.google.android.apps.nbu.files",
        "com.android.settings", "notepad.exe", "explorer.exe",
    ),
).flatMap { (category, identifiers) ->
    identifiers.map { it.lowercase(Locale.ROOT) to category }
}.toMap()

internal fun presetCategory(appKey: String): Category {
    if (!appKey.startsWith("id:")) return Category.PENDING
    val identifier = appKey.removePrefix("id:").trim().lowercase(Locale.ROOT)
    return presets[identifier] ?: Category.PENDING
}

internal fun categoryFor(appKey: String, overrides: Map<String, Category>): Category =
    overrides[appKey] ?: presetCategory(appKey)
