package com.K1rAQu.Machlator

/** A game asks for a line of text. Shown by DirectGames' own pages (ui/MacOverlay.kt); the game waits for [answer]. */
object TextPrompts {
    class Ask(val id: Int, val secure: Boolean, val title: String, val message: String, val text: String, val buttons: List<String>)

    @Volatile var show: ((Ask?) -> Unit)? = null

    /** [texts]: title, message, text, hint, then the buttons. */
    fun open(id: Int, secure: Boolean, texts: List<String>): Boolean {
        val to = show ?: return false
        if (texts.size < 5) return false
        to(Ask(id, secure, texts[0].trim(), texts[1].trim(), texts[2], texts.drop(4)))
        return true
    }

    fun answer(a: Ask, button: Int, text: String) { show?.invoke(null); MachlatorJni.nativeTextPromptAnswer(a.id, button, text.toByteArray()) }
}
