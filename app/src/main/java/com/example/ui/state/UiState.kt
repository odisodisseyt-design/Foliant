package com.example.ui.state

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

sealed interface AiStreamState {
    data object Idle : AiStreamState
    data object Loading : AiStreamState
    data class Streaming(val text: String) : AiStreamState
    data class Success(val text: String) : AiStreamState
    data class Error(val message: String) : AiStreamState
}

data class DictionaryCardResult(
    val word: String,
    val translation: String,
    val definition: String,
    val partOfSpeech: String,
    val synonyms: String,
    val exampleUsage: String,
    val sourceLang: String,
    val targetLang: String
)

sealed interface DictionaryLookupState {
    data object Idle : DictionaryLookupState
    data object Loading : DictionaryLookupState
    data class Success(val card: DictionaryCardResult) : DictionaryLookupState
    data class Error(val message: String) : DictionaryLookupState
}
