package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.ui.chat.LinkOpener
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.rememberPlatformContext

private const val TERMS_PAGE = "terms"
private const val PRIVACY_PAGE = "privacy"
private const val ACTIVATION_CODE_PAGE = "activation-code"

/** The address of the site page [page] in [language], the one the app text resolved to. */
internal fun sitePageUrl(language: String, page: String): String = "${AppConstants.Site.BASE_URL}/$language/$page/"

/** Opens the terms page of the site in the browser; the terms text lives only there. */
fun openTermsPage(context: PlatformContext, notifier: InAppNotifier) = openSitePage(context, notifier, TERMS_PAGE)

private fun openSitePage(context: PlatformContext, notifier: InAppNotifier, page: String) {
    val url = sitePageUrl(context.getString(R.string.site_language), page)
    if (!LinkOpener.open(context, url)) {
        notifier.show(R.string.chat_link_no_app, NoticeTone.Error)
    }
}

/** The small "Terms & Privacy Policy" link: using the app means accepting what that page says. */
@Composable
fun TermsPrivacyLink(modifier: Modifier = Modifier) {
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .clickable(role = Role.Button) { openTermsPage(context, notifier) },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.welcome_terms_privacy),
            fontFamily = Inter,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = NyxTheme.colors.contentSecondary,
            lineHeight = 18.sp,
            textDecoration = TextDecoration.Underline,
        )
    }
}

/** The two links a paywall must carry: "Terms of Use" and "Privacy Policy", each opening its site page. */
@Composable
fun PaywallLegalLinks(modifier: Modifier = Modifier) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium, Alignment.CenterHorizontally)) {
        SitePageTextLink(R.string.paywall_terms_link, TERMS_PAGE)
        SitePageTextLink(R.string.paywall_privacy_link, PRIVACY_PAGE)
    }
}

/** Where a build that sells nothing sends the person to buy an activation code: the site's activation code page. */
@Composable
fun PaywallCodeLink(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        SitePageTextLink(R.string.paywall_code_link, ACTIVATION_CODE_PAGE)
    }
}

@Composable
private fun SitePageTextLink(label: Int, page: String) {
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .clickable(role = Role.Button) { openSitePage(context, notifier, page) },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(label),
            fontFamily = Inter,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = NyxTheme.colors.contentSecondary,
            lineHeight = 18.sp,
            textDecoration = TextDecoration.Underline,
        )
    }
}
