// Compiled together with :textproc's sources by build-probe.sh (#153), so it runs the app's own
// command matcher and pipeline, not a port. Reads one utterance per line, `id \t before \t text
// \t dictated`, dictated being how many characters (UTF-16) at the end of before were dictated
// ("scratch that" removes no others, #164), with \\, \t and \n escaped, and writes `id \t tokens \t none \t commands \t all`:
//   tokens    Commands(editing = true, punctuation = true).split(text) on the raw text: T (wordy text),
//             NL, NP, SCR or P<mark>, joined with spaces
//   none      the field after TextPipeline.process with spokenCommands and spokenPunctuation off
//   commands  the same with spokenCommands on (the app's default)
//   all       the same with both on
package app.marmalade.stt.textproc

private val NONE = TextPipeline(TextProcConfig(spokenCommands = false, spokenPunctuation = false))
private val COMMANDS = TextPipeline(TextProcConfig(spokenCommands = true, spokenPunctuation = false))
private val ALL = TextPipeline(TextProcConfig(spokenCommands = true, spokenPunctuation = true))
private val SPLIT = Commands(editing = true, punctuation = true)

private fun unescape(s: String): String {
    val b = StringBuilder()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] })
            i += 2
        } else {
            b.append(c)
            i++
        }
    }
    return b.toString()
}

private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

private fun tokens(text: String): String = SPLIT.split(text).mapNotNull {
    when (it) {
        is Token.Text -> if (it.text.any { c -> c.isLetterOrDigit() }) "T" else null
        Token.NewLine -> "NL"
        Token.NewParagraph -> "NP"
        Token.Scratch -> "SCR"
        is Token.Punct -> "P" + it.mark
    }
}.joinToString(" ")

private fun field(p: TextPipeline, before: String, text: String, dictated: Int) =
    p.process(text, before = before, dictated = dictated).applyTo(before)

fun main() {
    val out = System.out.bufferedWriter()
    System.`in`.bufferedReader().forEachLine { line ->
        val parts = line.split('\t')
        require(parts.size == 4) { "want id, before, text, dictated: $line" }
        val (id, before, text) = Triple(parts[0], unescape(parts[1]), unescape(parts[2]))
        val dictated = parts[3].toInt()
        val cols = listOf(id, tokens(text)) + listOf(NONE, COMMANDS, ALL).map { field(it, before, text, dictated) }
        out.write(cols.joinToString("\t") { escape(it) })
        out.newLine()
    }
    out.flush()
}
