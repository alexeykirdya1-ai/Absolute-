package com.absolute.browser.preference

import com.absolute.browser.constant.DESKTOP_USER_AGENT
import com.absolute.browser.constant.MOBILE_USER_AGENT
import org.mozilla.geckoview.GeckoSession

/**
 * Return the user agent chosen by the user or the custom user agent entered by the user.
 */
fun UserPreferences.userAgent(): String =
    when (val choice = userAgentChoice) {
        1 -> GeckoSession.getDefaultUserAgent()
        2 -> DESKTOP_USER_AGENT
        3 -> MOBILE_USER_AGENT
        4 -> userAgentString.takeIf(String::isNotEmpty) ?: " "
        else -> throw UnsupportedOperationException("Unknown userAgentChoice: $choice")
    }
