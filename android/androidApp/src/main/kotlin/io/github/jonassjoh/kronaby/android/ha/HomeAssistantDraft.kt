package io.github.jonassjoh.kronaby.android.ha

/**
 * What is typed for Home Assistant in Settings and not saved yet; null = nothing. In memory only, so leaving the page
 * loses nothing and the token is stored nowhere before Save.
 */
internal object HomeAssistantDraft {
    var url: String? = null
    var token: String? = null
}
