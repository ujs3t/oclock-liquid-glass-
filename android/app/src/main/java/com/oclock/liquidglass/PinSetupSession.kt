package com.oclock.liquidglass

/** Setup-only state, independent of animation frames. A PIN is committed only after confirmation. */
internal class PinSetupSession {
    enum class Outcome { CONFIRM, SAVED, MISMATCH, INVALID }
    var length: Int = 6
        private set
    private var first: String? = null
    fun begin(length: Int) {
        this.length = if (length == 4) 4 else 6
        first = null
    }
    fun clear() { first = null }
    fun submit(code: String): Outcome {
        if (code.length != length || !code.all { it in '0'..'9' } || code == "000000") return Outcome.INVALID
        val expected = first
        first = null
        if (expected == null) {
            first = code
            return Outcome.CONFIRM
        }
        return if (code == expected) Outcome.SAVED else Outcome.MISMATCH
    }
}
