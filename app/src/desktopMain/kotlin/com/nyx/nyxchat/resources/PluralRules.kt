package com.nyx.nyxchat.resources

/** The CLDR plural category of a whole number, for the languages the app ships. */
internal object PluralRules {
    fun category(language: String, n: Int): String {
        val mod10 = n % 10
        val mod100 = n % 100
        return when (language) {
            "ja", "ko", "zh" -> "other"
            "fr", "pt" -> if (n == 0 || n == 1) {
                "one"
            } else if (n != 0 && n % 1_000_000 == 0) {
                "many"
            } else {
                "other"
            }
            "fa" -> if (n == 0 || n == 1) "one" else "other"
            "es", "it" -> if (n == 1) {
                "one"
            } else if (n != 0 && n % 1_000_000 == 0) {
                "many"
            } else {
                "other"
            }
            "ru" ->
                when {
                    mod10 == 1 && mod100 != 11 -> "one"
                    mod10 in 2..4 && mod100 !in 12..14 -> "few"
                    else -> "many"
                }
            "sr" ->
                when {
                    mod10 == 1 && mod100 != 11 -> "one"
                    mod10 in 2..4 && mod100 !in 12..14 -> "few"
                    else -> "other"
                }
            "ar" ->
                when {
                    n == 0 -> "zero"
                    n == 1 -> "one"
                    n == 2 -> "two"
                    mod100 in 3..10 -> "few"
                    mod100 in 11..99 -> "many"
                    else -> "other"
                }
            else -> if (n == 1) "one" else "other"
        }
    }
}
