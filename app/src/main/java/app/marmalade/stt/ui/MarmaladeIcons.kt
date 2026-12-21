package app.marmalade.stt.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Icons drawn in-tree rather than pulled from `material-icons-extended`.
 *
 * None of these glyphs are in `material-icons-core`, which is all
 * `material3` brings in. Adding the extended artifact for a handful of
 * glyphs would pull the whole Material catalogue into the build just to have
 * R8 throw ~99% of it away again. The path data is Material Icons' own
 * (Apache-2.0, covered by the AndroidX entry in the licenses catalog); the
 * Bug / LicenseDoc / Privacy glyphs match marmalade-tts-android's.
 */
object MarmaladeIcons {

    /** Microphone (material `mic` filled) — the Dictate tab. */
    val Mic: ImageVector by lazy {
        filled24(
            "M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 " +
                "5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 " +
                "11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z",
        )
    }

    /** Stop (material `stop` filled) — the Dictate mic button while listening. */
    val Stop: ImageVector by lazy {
        filled24("M6 6h12v12H6z")
    }

    /**
     * Keyboard (material `keyboard` outlined) — the voice keyboard's "Back to
     * keyboard" key (#228), as the Marmalade Assistant's Type chip.
     */
    val Keyboard: ImageVector by lazy {
        filled24(
            "M20 7v10H4V7h16m0-2H4c-1.1 0-1.99.9-1.99 2L2 17c0 1.1.9 2 2 2h16c1.1 0 2-.9 " +
                "2-2V7c0-1.1-.9-2-2-2zm-9 3h2v2h-2zm0 3h2v2h-2zM8 8h2v2H8zm0 3h2v2H8zm-3 " +
                "0h2v2H5zm0-3h2v2H5zm3 6h8v2H8zm6-3h2v2h-2zm0-3h2v2h-2zm3 3h2v2h-2zm0-3h2v2h-2z",
        )
    }

    /**
     * Backspace (material `backspace` outlined, the same line as ✕ and ✓) —
     * the voice keyboard's delete key (#168, #228). Mirrored in
     * right-to-left layouts, where it points the way the text is deleted.
     */
    val Backspace: ImageVector by lazy {
        filled24(
            "M22 3H7c-.69 0-1.23.35-1.59.88L0 12l5.41 8.11c.36.53.9.89 1.59.89h15c1.1 0 " +
                "2-.9 2-2V5c0-1.1-.9-2-2-2zm0 16H7.07L2.4 12l4.66-7H22v14zm-11.59-2L14 13.41 " +
                "17.59 17 19 15.59 15.41 12 19 8.41 17.59 7 14 10.59 10.41 7 9 8.41 12.59 12 9 15.59z",
            autoMirror = true,
        )
    }

    /** Copy (material `content_copy` filled) — the Dictate "Copy" button. */
    val Copy: ImageVector by lazy {
        filled24(
            "M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 " +
                "1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z",
        )
    }

    /** Audio file (material `audio_file` filled) — the Dictate "Transcribe" button (#137, #276). */
    val AudioFile: ImageVector by lazy {
        filled24(
            "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 " +
                "2-2V8l-6-6zm2 11h-3v3.75c0 1.24-1.01 2.25-2.25 2.25S8.5 18.01 " +
                "8.5 16.75s1.01-2.25 2.25-2.25c.46 0 .89.14 1.25.38V11h4v2zm-3-4V3.5L18.5 9H13z",
        )
    }

    /** Bug (material `bug_report` outline) — the About "Report a bug" row. */
    val Bug: ImageVector by lazy {
        filled24(
            "M20 8h-2.81c-.45-.78-1.07-1.45-1.82-1.96L17 4.41 15.59 3l-2.17 " +
                "2.17C12.96 5.06 12.49 5 12 5c-.49 0-.96.06-1.41.17L8.41 3 " +
                "7 4.41l1.62 1.63C7.88 6.55 7.26 7.22 6.81 8H4v2h2.09c-.05.33" +
                "-.09.66-.09 1v1H4v2h2v1c0 .34.04.67.09 1H4v2h2.81c1.04 1.79 " +
                "2.97 3 5.19 3s4.15-1.21 5.19-3H20v-2h-2.09c.05-.33.09-.66.09" +
                "-1v-1h2v-2h-2v-1c0-.34-.04-.67-.09-1H20V8zm-6 8h-4v-2h4v2zm0" +
                "-4h-4v-2h4v2z",
        )
    }

    /**
     * Document with text lines (material `description` filled) — the About
     * "Open-source licenses" row.
     */
    val LicenseDoc: ImageVector by lazy {
        filled24(
            "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2h12.01c1.1 " +
                "0 1.99-.9 1.99-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V" +
                "3.5L18.5 9H13z",
        )
    }

    /**
     * About "Privacy policy" row. A plain shield — reads as protection /
     * policy without implying account security the way a padlock would.
     */
    val Privacy: ImageVector by lazy {
        filled24("M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4z")
    }

    /** Save (material `save_alt` filled) — the Dictate done card's "Save as file" (#222). */
    val SaveFile: ImageVector by lazy {
        filled24("M19 12v7H5v-7H3v7c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2v-7h-2zm-6 .67l2.59-2.58L17 11.5l-5 5-5-5 1.41-1.41L11 12.67V3h2z")
    }

    /**
     * Bluetooth (material `bluetooth` filled) — the voice keyboard's headset
     * mic key while the phone's mic is used (#246).
     */
    val Bluetooth: ImageVector by lazy {
        filled24(
            "M17.71 7.71L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 " +
                "4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88z",
        )
    }

    /**
     * Bluetooth connected (material `bluetooth_connected` filled, a dot
     * either side) — the headset mic key while the headset's mic is used
     * (#246): it reads by its shape as well as its colour.
     */
    val BluetoothConnected: ImageVector by lazy {
        filled24(
            "M7 12l-2-2-2 2 2 2 2-2zm10.71-4.29L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1" +
                "l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 " +
                "1.88zM19 10l-2 2 2 2 2-2-2-2z",
        )
    }

    /** Download (material `download` filled) — the Engines rows' download disc. */
    val Download: ImageVector by lazy {
        filled24("M5 20h14v-2H5v2zM19 9h-4V3H9v6H5l7 7 7-7z")
    }

    /** Translate (material `translate` filled, 文A): "Languages you speak" (#103, #244). */
    val Translate: ImageVector by lazy {
        filled24(
            "M12.87 15.07l-2.54-2.51.03-.03A17.52 17.52 0 0 0 14.07 6H17V4h-7V2H8v2H1v2h11.17C11.5 " +
                "7.92 10.44 9.75 9 11.35 8.07 10.32 7.3 9.19 6.69 8h-2c.73 1.63 1.73 3.17 2.98 4.56l-5.09 " +
                "5.02L4 19l5-5 3.11 3.11.76-2.04zM18.5 10h-2L12 22h2l1.12-3h4.75L21 22h2l-4.5-12zm-2.62 " +
                "7l1.62-4.33L19.12 17h-3.24z",
        )
    }

    private fun filled24(pathData: String, autoMirror: Boolean = false): ImageVector =
        ImageVector.Builder(
            name = "MarmaladeIcon",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).addFilled(pathData).build()

    /**
     * Fills with black, not with the theme colour: `Icon` tints the whole
     * vector with `LocalContentColor`, so the authored colour only has to
     * be opaque. Using the theme here would double-tint.
     */
    private fun ImageVector.Builder.addFilled(pathData: String) = apply {
        addPath(pathData = addPathNodes(pathData), fill = SolidColor(Color.Black))
    }
}
