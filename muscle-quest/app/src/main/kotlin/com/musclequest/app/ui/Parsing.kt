package com.musclequest.app.ui

/**
 * Parses a decimal the user typed into a text field.
 *
 * Accepts ',' as well as '.' as the decimal separator: on comma-locale devices the IME's
 * KeyboardType.Decimal key commits ',', and Compose does not filter it out. Surrounding
 * whitespace is ignored, and NaN/Infinity are rejected.
 */
internal fun String.toDecimalOrNull(): Double? =
    trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

/** Parses a whole number the user typed into a text field, ignoring surrounding whitespace. */
internal fun String.toWholeNumberOrNull(): Int? = trim().toIntOrNull()
