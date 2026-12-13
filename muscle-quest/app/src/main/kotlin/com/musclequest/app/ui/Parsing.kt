package com.musclequest.app.ui

// [0-9] rather than \d: Android's java.util.regex is ICU-backed, where \d matches any Unicode
// digit, and toDoubleOrNull only reads ASCII ones. Other scripts' digits are folded to ASCII
// before matching (see asciiDigits).
private val plainDecimal = Regex("[0-9]+(?:[.,][0-9]{1,2})?|[.,][0-9]{1,2}")

// Nine digits always fit in an Int.
private val plainWholeNumber = Regex("[0-9]{1,9}")

/**
 * Rewrites every Unicode decimal digit as its ASCII digit, so input from a keyboard that types
 * Arabic-Indic ("١٢"), Persian ("۱۲") or fullwidth ("１２") digits parses the same as "12".
 */
private fun String.asciiDigits(): String =
    map { c -> c.digitToIntOrNull()?.let { '0' + it } ?: c }.joinToString("")

/**
 * Parses a decimal the user typed into a text field: digits, optionally followed by one '.' or
 * ',' and one or two more digits ("182.5", "171,4", ".5"). Digits may be in any script.
 * Surrounding whitespace is ignored.
 *
 * ',' is accepted because on comma-locale devices the IME's KeyboardType.Decimal key commits
 * ',', and Compose does not filter it out. Anything else returns null instead of a guess:
 * thousands separators ("1,000" and "1.000" would otherwise read as 1.0), signs, exponents,
 * hex, type suffixes and NaN/Infinity.
 */
internal fun String.toDecimalOrNull(): Double? =
    trim()
        .asciiDigits()
        .takeIf { plainDecimal.matches(it) }
        ?.replace(',', '.')
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() }

/**
 * Parses a whole number the user typed into a text field: one to nine digits in any script,
 * no sign. Surrounding whitespace is ignored.
 */
internal fun String.toWholeNumberOrNull(): Int? =
    trim().asciiDigits().takeIf { plainWholeNumber.matches(it) }?.toIntOrNull()
