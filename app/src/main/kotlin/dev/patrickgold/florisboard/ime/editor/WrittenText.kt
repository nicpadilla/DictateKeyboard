package dev.patrickgold.florisboard.ime.editor

/**
 * Whether [this], as an editor holds it, is the [written] text. Some editors set their own quotation marks and hold
 * `don’t` where the keyboard wrote `don't`: that is the keyboard's word all the same, and as long as before.
 */
internal fun CharSequence.readsAs(written: CharSequence): Boolean =
    length == written.length && indices.all { this[it].straightened() == written[it].straightened() }

/** Whether [this] ends in the [written] text ([readsAs]). */
internal fun CharSequence.endsAsWritten(written: CharSequence): Boolean =
    length >= written.length && subSequence(length - written.length, length).readsAs(written)

/** Whether the [written] text stands at [index] in [this] ([readsAs]). */
internal fun CharSequence.holdsAsWritten(written: CharSequence, index: Int = 0): Boolean =
    index >= 0 && index + written.length <= length && subSequence(index, index + written.length).readsAs(written)

private fun Char.straightened(): Char = if (this == '’') '\'' else this
