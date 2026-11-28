package dev.emil.hikari.core.data.platform

import platform.Foundation.NSLocale
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode

/** `de-DE` style locale for API requests, like Android's [LocaleProvider]. */
fun iosLocaleProvider(): LocaleProvider = LocaleProvider {
    val l = NSLocale.currentLocale
    val country = l.countryCode
    if (country.isNullOrBlank()) l.languageCode else "${l.languageCode}-$country"
}
