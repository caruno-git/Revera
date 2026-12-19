package app.myspoti.host.android

internal object BrowserLanguage {
    fun header(tags: List<String>): String = tags.filter { it.isNotBlank() }
        .mapIndexed { i, tag -> if (i == 0) tag else "$tag;q=0.${maxOf(1, 10 - i)}" }
        .joinToString(",")
}
