package com.mhrshadfm.chaostamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramUrlPolicyTest {

    @Test
    fun buildUserAgent_stripsWebViewMarkersOnSamsungAndroid13() {
        val samsungWebViewUa =
            "Mozilla/5.0 (Linux; Android 13; SM-G781B Build/TP1A.220624.014; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/126.0.6478.122 Mobile Safari/537.36"

        val cleaned = InstagramUrlPolicy.buildUserAgent(samsungWebViewUa, desktopMode = false)

        assertFalse("Should strip '; wv' WebView token", cleaned.contains("; wv"))
        assertFalse("Should strip legacy Version/x.y token", cleaned.contains("Version/4.0"))
        assertTrue("Should preserve Samsung S20 FE 5G model identifier", cleaned.contains("SM-G781B"))
        assertTrue("Should preserve Mobile Safari token", cleaned.contains("Mobile Safari/537.36"))
    }

    @Test
    fun buildUserAgent_handlesBlankAndDesktopMode() {
        val fallback = InstagramUrlPolicy.buildUserAgent("   ", desktopMode = false)
        assertTrue(fallback.contains("Android 13"))
        assertFalse(fallback.contains("; wv"))

        val desktop = InstagramUrlPolicy.buildUserAgent(fallback, desktopMode = true)
        assertTrue(desktop.contains("X11; Linux x86_64"))
        assertFalse(desktop.contains("Mobile"))
    }

    @Test
    fun isStrictInstagramOrigin_enforcesHttpsAndExactRootDomains() {
        assertTrue(InstagramUrlPolicy.isStrictInstagramOrigin("https://www.instagram.com"))
        assertTrue(InstagramUrlPolicy.isStrictInstagramOrigin("https://instagram.com/natgeo/"))
        assertTrue(InstagramUrlPolicy.isStrictInstagramOrigin("https://www.instagram.com/user/following/"))

        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin("http://www.instagram.com"))
        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin("https://m.facebook.com"))
        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin("https://instagram.com.evil.example"))
        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin("https://notinstagram.com"))
        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin("javascript:alert(1)"))
        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin(""))
        assertFalse(InstagramUrlPolicy.isStrictInstagramOrigin(null))
    }

    @Test
    fun evaluateInstagramNavigation_allowsStandardIgAndAuthOrigins() {
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation("https://www.instagram.com/"),
        )
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation("https://www.instagram.com/mhrshadfm/following/"),
        )
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation("https://m.facebook.com/login.php"),
        )
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation("https://accounts.google.com/o/oauth2/auth"),
        )
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation("about:blank"),
        )
    }

    @Test
    fun evaluateInstagramNavigation_rewritesMobileUnderscoreUAndHttpUrls() {
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/natgeo/?hl=en"),
            InstagramUrlPolicy.evaluateInstagramNavigation("https://www.instagram.com/_u/natgeo/?hl=en"),
        )
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("https://www.instagram.com/_u/"),
        )
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/nasa/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("http://instagram.com/nasa/"),
        )
        // External plain-http links open in the user's browser (never inside the IG WebView)
        assertEquals(
            NavigationDecision.OpenExternalBrowser("http://insecure.example.com/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("http://insecure.example.com/"),
        )
    }

    @Test
    fun evaluateInstagramNavigation_opensHttpLinksWithAnUnderscoreInTheHost() {
        // java.net.URI has no host for such a name, although browsers open it.
        assertEquals(
            NavigationDecision.OpenExternalBrowser("http://my_shop.example.com/sale"),
            InstagramUrlPolicy.evaluateInstagramNavigation("http://my_shop.example.com/sale"),
        )
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation("http:///no-host"),
        )
    }

    @Test
    fun evaluateInstagramNavigation_rewritesIntentAndInstagramDeepLinksInsideWebView() {
        val intentDirect =
            "intent://instagram.com/_u/natgeo/#Intent;package=com.instagram.android;scheme=https;end"
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/natgeo/"),
            InstagramUrlPolicy.evaluateInstagramNavigation(intentDirect),
        )

        val intentWithFallback =
            "intent://user?username=design.lab#Intent;scheme=instagram;package=com.instagram.android;" +
                "S.browser_fallback_url=https%3A%2F%2Fwww.instagram.com%2Fdesign.lab%2F;end"
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/design.lab/"),
            InstagramUrlPolicy.evaluateInstagramNavigation(intentWithFallback),
        )

        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/nat_geo/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("instagram://user?username=@Nat_Geo"),
        )
    }

    @Test
    fun evaluateInstagramNavigation_blocksMaliciousSchemesAndRoutesExternalHttpsToBrowser() {
        val maliciousIntent =
            "intent://evil.example.com/steal#Intent;scheme=https;" +
                "S.browser_fallback_url=https%3A%2F%2Fevil.example.com%2Fphish;end"
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation(maliciousIntent),
        )
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation("instagram://user?username=../admin"),
        )
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation("instagram://camera"),
        )
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation("javascript:alert(document.cookie)"),
        )
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation("file:///data/data/com.mhrshadfm.chaostamer/files/state.json"),
        )
        assertEquals(
            NavigationDecision.BlockExternalScheme,
            InstagramUrlPolicy.evaluateInstagramNavigation(""),
        )
        assertEquals(
            NavigationDecision.OpenExternalBrowser("https://linktr.ee/creator"),
            InstagramUrlPolicy.evaluateInstagramNavigation("https://linktr.ee/creator"),
        )
    }

    @Test
    fun evaluateInstagramNavigation_canonicalizesMobileSubdomainsAllowsRfc3986OauthQueriesAndRewritesBareIgIntents() {
        // 1. Canonicalize m.instagram.com and bare instagram.com to www.instagram.com so
        // DocumentStartJavaScript, WebMessageListener, and sessionStorage never split origins
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/mhrshadfm/following/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("https://m.instagram.com/mhrshadfm/following/"),
        )
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/natgeo/?hl=en"),
            InstagramUrlPolicy.evaluateInstagramNavigation("https://instagram.com/natgeo/?hl=en"),
        )

        // 2. Allow Meta/Google OAuth & Instagram challenge URLs containing {}, |, or [] in query strings
        val oauthWithJsonStateAndPipes =
            "https://m.facebook.com/dialog/oauth?client_id=123&scope=public_profile|email&state={\"ig_login\":true,\"arr\":[1,2]}"
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation(oauthWithJsonStateAndPipes),
        )

        val igChallengeWithBraces =
            "https://www.instagram.com/challenge/?next=/natgeo/&context={\"step\":\"verify\"}"
        assertEquals(
            NavigationDecision.AllowInWebView,
            InstagramUrlPolicy.evaluateInstagramNavigation(igChallengeWithBraces),
        )
        assertTrue(InstagramUrlPolicy.isStrictInstagramOrigin(igChallengeWithBraces))

        // 3. Rewrite intent://user?username=...;scheme=instagram without S.browser_fallback_url
        val intentWithoutFallback =
            "intent://user?username=tehran_art#Intent;scheme=instagram;package=com.instagram.android;end"
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/tehran_art/"),
            InstagramUrlPolicy.evaluateInstagramNavigation(intentWithoutFallback),
        )
    }

    @Test
    fun evaluateInstagramNavigation_keepsInstagramSubdomainsOfAppLinks() {
        // The Help Center and the l.instagram.com link redirect don't exist on www.instagram.com.
        assertEquals(
            NavigationDecision.RewriteToHttps("https://help.instagram.com/519522125107875?ref=dp"),
            InstagramUrlPolicy.evaluateInstagramNavigation(
                "intent://help.instagram.com/519522125107875?ref=dp#Intent;scheme=https;end",
            ),
        )
        assertEquals(
            NavigationDecision.RewriteToHttps("https://l.instagram.com/?u=https%3A%2F%2Fexample.com%2F"),
            InstagramUrlPolicy.evaluateInstagramNavigation(
                "intent://browser/#Intent;scheme=https;" +
                    "S.browser_fallback_url=https%3A%2F%2Fl.instagram.com%2F%3Fu%3Dhttps%253A%252F%252Fexample.com%252F;end",
            ),
        )
        assertEquals(
            NavigationDecision.RewriteToHttps("https://help.instagram.com/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("https://help.instagram.com"),
        )
        // Both addresses of the site itself still end up on www.
        assertEquals(
            NavigationDecision.RewriteToHttps("https://www.instagram.com/natgeo/"),
            InstagramUrlPolicy.evaluateInstagramNavigation("intent://m.instagram.com/_u/natgeo/#Intent;scheme=https;end"),
        )
    }
}
