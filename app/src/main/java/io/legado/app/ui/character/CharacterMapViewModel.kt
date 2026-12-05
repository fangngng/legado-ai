package io.legado.app.ui.character

import android.app.Application
import com.google.gson.Gson
import io.legado.app.base.BaseViewModel
import io.legado.app.help.ai.MapEventAnalyzer
import io.legado.app.utils.MD5Utils
import splitties.init.appCtx
import java.io.File

class CharacterMapViewModel(application: Application) : BaseViewModel(application) {

    private val gson = Gson()

    fun loadOrGenerate(
        bookUrl: String,
        currentChapter: Int,
        force: Boolean,
        onSuccess: (MapEventAnalyzer.MapLayer) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        execute {
            val file = cacheFile(bookUrl)
            if (!force) {
                runCatching {
                    gson.fromJson(file.readText(), MapEventAnalyzer.MapLayer::class.java)
                }.getOrNull()
                    ?.takeIf { it.campaignJson.isNotBlank() && it.endChapterIndex == currentChapter }
                    ?.let { return@execute it }
            }
            val layer = MapEventAnalyzer.generate(bookUrl, currentChapter)
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText(gson.toJson(layer))
            }
            layer
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            onError.invoke(it)
        }
    }

    private fun cacheFile(bookUrl: String): File =
        File(appCtx.filesDir, "map-campaign/${MD5Utils.md5Encode16(bookUrl)}.json")
}
