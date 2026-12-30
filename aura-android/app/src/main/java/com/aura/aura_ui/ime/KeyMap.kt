package com.aura.aura_ui.ime

/** Which set of keys is showing. */
enum class KeyLayer { LETTERS, CAPITALS, SYMBOLS, MORE }

/** The keys of AURA's keyboard, and which one makes a character. */
object KeyMap {
    const val SHIFT = "⇧"
    const val DELETE = "⌫"
    const val ENTER = "⏎"
    const val SPACE = "space"

    private fun keys(row: String) = row.split(' ')

    private val rows: Map<KeyLayer, List<List<String>>> = mapOf(
        KeyLayer.LETTERS to listOf("q w e r t y u i o p", "a s d f g h j k l", "$SHIFT z x c v b n m $DELETE", "123 , $SPACE . $ENTER"),
        KeyLayer.CAPITALS to listOf("Q W E R T Y U I O P", "A S D F G H J K L", "$SHIFT Z X C V B N M $DELETE", "123 , $SPACE . $ENTER"),
        KeyLayer.SYMBOLS to listOf("1 2 3 4 5 6 7 8 9 0", "@ # \$ _ & - + ( ) /", "=\\< * \" ' : ; ! ? $DELETE", "ABC , $SPACE . $ENTER"),
        KeyLayer.MORE to listOf("~ ` | • √ π ÷ × ° ∆", "£ ¢ € ¥ ₹ ^ = { } \\", "123 % < > [ ] © … $DELETE", "ABC , $SPACE . $ENTER"),
    ).mapValues { (_, rows) -> rows.map(::keys) }

    fun rows(layer: KeyLayer): List<List<String>> = rows.getValue(layer)

    /**
     * The key for [piece], looked for in the showing layer first so the keys do not jump around.
     * Null for what no key makes, such as an emoji.
     */
    fun keyFor(piece: String, showing: KeyLayer = KeyLayer.LETTERS): Pair<KeyLayer, String>? {
        val label = when {
            piece.isEmpty() -> DELETE
            '\n' in piece -> ENTER
            piece.isBlank() -> SPACE
            else -> piece.trim().takeLast(1)
        }
        return (listOf(showing) + KeyLayer.entries).firstOrNull { layer -> rows(layer).any { label in it } }?.let { it to label }
    }
}
