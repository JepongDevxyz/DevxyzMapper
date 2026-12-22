package com.jepongdevxyz.devxyzmapper

import android.graphics.Color

/**
 * Design tokens — the CSS-variable equivalent for this app.
 * Every screen reads colors from here, never hardcoded values,
 * so light/dark stay in sync (Jepong's standing UI rule).
 */
data class Tokens(
    val bg: Int, val card: Int, val cardMuted: Int, val ink: Int,
    val muted: Int, val line: Int, val accent: Int, val onAccent: Int,
    val chip: Int, val residential: Int, val carrier: Int,
    val datacenter: Int, val unknown: Int, val danger: Int, val ok: Int
)

object Theme {
    val light = Tokens(
        bg = Color.parseColor("#F6F7F9"), card = Color.parseColor("#FFFFFF"),
        cardMuted = Color.parseColor("#EEF2F7"), ink = Color.parseColor("#101828"),
        muted = Color.parseColor("#667085"), line = Color.parseColor("#E4E7EC"),
        accent = Color.parseColor("#2563EB"), onAccent = Color.WHITE,
        chip = Color.parseColor("#EAF0FE"),
        residential = Color.parseColor("#067647"), carrier = Color.parseColor("#B54708"),
        datacenter = Color.parseColor("#B42318"), unknown = Color.parseColor("#667085"),
        danger = Color.parseColor("#B42318"), ok = Color.parseColor("#067647")
    )
    val dark = Tokens(
        bg = Color.parseColor("#0B0F14"), card = Color.parseColor("#151B24"),
        cardMuted = Color.parseColor("#1C2531"), ink = Color.parseColor("#F2F4F7"),
        muted = Color.parseColor("#98A2B3"), line = Color.parseColor("#26303D"),
        accent = Color.parseColor("#5B8CFF"), onAccent = Color.WHITE,
        chip = Color.parseColor("#1D2A44"),
        residential = Color.parseColor("#32D583"), carrier = Color.parseColor("#FDB022"),
        datacenter = Color.parseColor("#F97066"), unknown = Color.parseColor("#98A2B3"),
        danger = Color.parseColor("#F97066"), ok = Color.parseColor("#32D583")
    )

    fun tierColor(t: Tokens, tier: String): Int = when (tier) {
        "residential" -> t.residential
        "carrier" -> t.carrier
        "datacenter" -> t.datacenter
        else -> t.unknown
    }

    fun tierLabel(tier: String): String = when (tier) {
        "residential" -> "Residential"
        "carrier" -> "Carrier"
        "datacenter" -> "Datacenter"
        else -> "Unknown"
    }
}
