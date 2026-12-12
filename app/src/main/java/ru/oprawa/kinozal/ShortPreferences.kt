package ru.oprawa.kinozal

internal const val SHORT_PREVIEW_DELAY_MS = 800L
internal const val SHORT_PANEL_DURATION_MS = 2000L

internal enum class ShortPanelMode(val label: String) {
    ON_OK("По OK"), TWO_SECONDS("2 секунды"), ALWAYS("Всегда");

    companion object {
        fun read(index: Int) = entries.getOrNull(index) ?: ON_OK
    }
}

internal enum class ShortPreviewMode(val label: String) {
    OFF("Выкл."), MUTED("Без звука"), SOUND("Со звуком");

    companion object {
        fun read(index: Int) = entries.getOrNull(index) ?: MUTED
    }
}
