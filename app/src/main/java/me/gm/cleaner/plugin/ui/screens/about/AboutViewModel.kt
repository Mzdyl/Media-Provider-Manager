package me.gm.cleaner.plugin.ui.screens.about

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.data.github.ReadmeRepository
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class AboutViewModel @Inject constructor(
    private val repository: ReadmeRepository,
) : ViewModel() {
    @Volatile
    private var rawReadme: Result<String> = Result.failure(UninitializedPropertyAccessException())
    private var cachedLanguageTag: String? = null
    private var activeRequest: Deferred<Result<String>>? = null
    private var requestGeneration: Long = 0L

    fun getRawReadmeAsync(languageTag: String = Locale.getDefault().toLanguageTag()): Deferred<Result<String>> {
        if (rawReadme.isSuccess && cachedLanguageTag == languageTag) {
            return viewModelScope.async { rawReadme }
        }
        activeRequest?.cancel()
        val generation = ++requestGeneration
        val deferred = viewModelScope.async {
            val result = withContext(Dispatchers.IO) {
                repository.getRawReadme(languageTag)
            }
            if (generation == requestGeneration) {
                rawReadme = result
                cachedLanguageTag = languageTag
            }
            result
        }
        activeRequest = deferred
        return deferred
    }
}
