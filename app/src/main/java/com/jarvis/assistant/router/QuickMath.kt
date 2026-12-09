package com.jarvis.assistant.router

import com.jarvis.assistant.memory.WorkoutLog
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Sums, percentages and unit conversions answered on the spot, with no internet and no model: "what is 15 percent of 2400",
 * "twelve times seven", "convert 5 kilometers to miles", "98.6 fahrenheit in celsius".
 */
object QuickMath {
    fun answer(text: String): String? = runCatching { convert(text) ?: calculate(text) }.getOrNull()

    // ---------------- calculating ----------------

    private val LEAD = Regex("^(?:please |jarvis )?(?:what is|what's|whats|what s|calculate|compute|work out|how much is|how many is|solve|find|tell me|the answer to|can you calculate|can you tell me)\\s+(?:the\\s+)?")

    private fun calculate(raw: String): String? {
        var t = " " + WorkoutLog.numberWordsToDigits(raw.lowercase().trim().trimEnd('?', '.', '!')) + " "
        t = LEAD.replace(t.trim(), "").let { " $it " }
        val spoken = listOf(
            " plus " to " + ", " minus " to " - ", " times " to " * ", " multiplied by " to " * ", " into " to " * ", " divided by " to " / ", " over " to " / ",
            " to the power of " to " ^ ", " power " to " ^ ", " mod " to " % ", " x " to " * ", " × " to " * ", " ÷ " to " / ",
        )
        for ((a, b) in spoken) t = t.replace(a, b)
        // "15 percent of 2400" -> 15 / 100 * 2400
        t = Regex("""(\d+(?:\.\d+)?)\s*(?:%|percent|per cent)\s*of\s*""").replace(t) { "(${it.groupValues[1]} / 100) * " }
        t = Regex("""square root of (\d+(?:\.\d+)?)""").replace(t) { "sqrt(${it.groupValues[1]})" }
        t = Regex("""(?:the )?square of (\d+(?:\.\d+)?)""").replace(t) { "(${it.groupValues[1]} ^ 2)" }
        t = Regex("""(?:the )?cube of (\d+(?:\.\d+)?)""").replace(t) { "(${it.groupValues[1]} ^ 3)" }
        t = Regex("""half of (\d+(?:\.\d+)?)""").replace(t) { "(${it.groupValues[1]} / 2)" }
        t = Regex("""double (\d+(?:\.\d+)?)""").replace(t) { "(${it.groupValues[1]} * 2)" }
        t = t.replace(" is ", " ").trim()
        if (!Regex("""^[\d\s+\-*/^%().sqrt]+$""").matches(t)) return null
        if (!Regex("""[+\-*/^%]|sqrt""").containsMatchIn(t)) return null // just a number: not a sum
        if (!t.any { it.isDigit() }) return null
        val value = Parser(t).parse() ?: return null
        return "${pretty(raw)} is ${format(value)}."
    }

    private fun pretty(raw: String) = LEAD.replace(raw.lowercase().trim().trimEnd('?', '.', '!'), "").trim().replaceFirstChar { it.uppercase() }

    fun format(v: Double): String {
        if (v.isNaN() || v.isInfinite()) throw ArithmeticException()
        val rounded = Math.round(v * 1_000_000.0) / 1_000_000.0
        return if (rounded % 1.0 == 0.0 && kotlin.math.abs(rounded) < 1e15) rounded.toLong().toString() else rounded.toString().trimEnd('0').trimEnd('.')
    }

    /** A small recursive-descent calculator: + - * / % ^ sqrt( ) and unary minus. */
    private class Parser(val src: String) {
        var pos = 0
        fun parse(): Double? = runCatching { val v = expr(); skip(); if (pos == src.length) v else null }.getOrNull()
        fun skip() { while (pos < src.length && src[pos] == ' ') pos++ }
        fun peek(): Char? { skip(); return src.getOrNull(pos) }
        fun expr(): Double { var v = term(); while (true) { when (peek()) { '+' -> { pos++; v += term() }; '-' -> { pos++; v -= term() }; else -> return v } } }
        fun term(): Double { var v = power(); while (true) { when (peek()) { '*' -> { pos++; v *= power() }; '/' -> { pos++; v /= power() }; '%' -> { pos++; v %= power() }; else -> return v } } }
        fun power(): Double { val b = unary(); return if (peek() == '^') { pos++; b.pow(power()) } else b }
        fun unary(): Double = if (peek() == '-') { pos++; -unary() } else primary()
        fun primary(): Double {
            skip()
            if (src.startsWith("sqrt", pos)) { pos += 4; return sqrt(primary()) }
            if (peek() == '(') { pos++; val v = expr(); if (peek() != ')') throw IllegalStateException(); pos++; return v }
            val start = pos
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
            if (start == pos) throw IllegalStateException()
            return src.substring(start, pos).toDouble()
        }
    }

    // ---------------- converting ----------------

    private class Unit(val names: List<String>, val factor: Double, val label: String)

    private val LENGTH = listOf(
        Unit(listOf("km", "kilometer", "kilometers", "kilometre", "kilometres", "kms"), 1000.0, "kilometers"),
        Unit(listOf("m", "meter", "meters", "metre", "metres"), 1.0, "meters"),
        Unit(listOf("cm", "centimeter", "centimeters", "centimetre", "centimetres"), 0.01, "centimeters"),
        Unit(listOf("mm", "millimeter", "millimeters"), 0.001, "millimeters"),
        Unit(listOf("mile", "miles", "mi"), 1609.344, "miles"),
        Unit(listOf("yard", "yards", "yd"), 0.9144, "yards"),
        Unit(listOf("foot", "feet", "ft"), 0.3048, "feet"),
        Unit(listOf("inch", "inches", "in"), 0.0254, "inches"),
    )
    private val MASS = listOf(
        Unit(listOf("kg", "kgs", "kilo", "kilos", "kilogram", "kilograms"), 1.0, "kilograms"),
        Unit(listOf("g", "gram", "grams"), 0.001, "grams"),
        Unit(listOf("mg", "milligram", "milligrams"), 0.000001, "milligrams"),
        Unit(listOf("lb", "lbs", "pound", "pounds"), 0.45359237, "pounds"),
        Unit(listOf("oz", "ounce", "ounces"), 0.0283495, "ounces"),
        Unit(listOf("quintal", "quintals"), 100.0, "quintals"),
        Unit(listOf("tonne", "tonnes", "ton", "tons"), 1000.0, "tonnes"),
    )
    private val VOLUME = listOf(
        Unit(listOf("l", "liter", "liters", "litre", "litres"), 1.0, "liters"),
        Unit(listOf("ml", "milliliter", "milliliters", "millilitre", "millilitres"), 0.001, "milliliters"),
        Unit(listOf("gallon", "gallons", "gal"), 3.78541, "gallons"),
        Unit(listOf("cup", "cups"), 0.236588, "cups"),
        Unit(listOf("tablespoon", "tablespoons", "tbsp"), 0.0147868, "tablespoons"),
        Unit(listOf("teaspoon", "teaspoons", "tsp"), 0.00492892, "teaspoons"),
    )
    private val SPEED = listOf(
        Unit(listOf("kmph", "km/h", "kph", "kmh"), 1.0, "kilometers per hour"),
        Unit(listOf("mph"), 1.609344, "miles per hour"),
        Unit(listOf("m/s", "mps"), 3.6, "meters per second"),
        Unit(listOf("knots", "knot"), 1.852, "knots"),
    )
    private val CATEGORIES = listOf(LENGTH, MASS, VOLUME, SPEED)

    private val CONVERT = Regex("""^(?:please |jarvis )?(?:convert |what is |what's |whats |what s |how much is |how many )?(-?\d+(?:\.\d+)?)\s*([a-z°/ ]{1,22}?)\s+(?:to|in|into|equal to|equals in)\s+([a-z°/ ]{1,22}?)\s*[?.!]*$""")

    private fun find(list: List<Unit>, name: String) = list.firstOrNull { name in it.names }

    private fun convert(raw: String): String? {
        val t = WorkoutLog.numberWordsToDigits(raw.lowercase().trim()).replace("degrees ", "").replace("degree ", "").replace("fahrenheit", "f").replace("celsius", "c").replace("centigrade", "c").replace("kelvin", "k")
        val m = CONVERT.find(t) ?: return null
        val value = m.groupValues[1].toDouble()
        val from = m.groupValues[2].trim().removeSuffix(" of")
        val to = m.groupValues[3].trim()
        // temperature
        val temps = mapOf("c" to "Celsius", "°c" to "Celsius", "f" to "Fahrenheit", "°f" to "Fahrenheit", "k" to "Kelvin")
        if (from in temps && to in temps) {
            val celsius = when (from.removePrefix("°")) { "c" -> value; "f" -> (value - 32) * 5 / 9; else -> value - 273.15 }
            val out = when (to.removePrefix("°")) { "c" -> celsius; "f" -> celsius * 9 / 5 + 32; else -> celsius + 273.15 }
            return "${format(value)} degrees ${temps.getValue(from)} is ${format(Math.round(out * 100) / 100.0)} degrees ${temps.getValue(to)}."
        }
        for (cat in CATEGORIES) {
            val a = find(cat, from) ?: continue
            val b = find(cat, to) ?: continue
            val out = value * a.factor / b.factor
            return "${format(value)} ${a.label} is ${format(Math.round(out * 10_000) / 10_000.0)} ${b.label}."
        }
        return null
    }
}
