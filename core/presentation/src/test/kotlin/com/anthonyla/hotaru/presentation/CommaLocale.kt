package com.anthonyla.hotaru.presentation

import java.util.Locale

internal inline fun inCommaLocale(block: () -> Unit) {
    val default = Locale.getDefault()
    Locale.setDefault(Locale.GERMANY)
    try {
        block()
    } finally {
        Locale.setDefault(default)
    }
}
