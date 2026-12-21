package app.marmalade.stt.ime

import android.text.InputType

/**
 * A hidden password, text or number: the delete key takes one character there (#228), and
 * no full stop is held for it (#249, [HeldStops.fieldOf]). Not `VISIBLE_PASSWORD`: ordinary
 * fields use it to turn autocorrect off, and their text is on show anyway.
 */
internal fun isPassword(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}
