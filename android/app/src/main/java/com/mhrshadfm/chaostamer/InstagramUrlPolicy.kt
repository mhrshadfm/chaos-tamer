package com.mhrshadfm.chaostamer

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

sealed class NavigationDecision {
    data object AllowInWebView : NavigationDecision()
    data class RewriteToHttps(val httpsUrl: String) : NavigationDecision()
    data object BlockExternalScheme : NavigationDecision()
    data class OpenExternalBrowser(val httpsUrl: String) : NavigationDecision()
}

object InstagramUrlPolicy {
    private val USERNAME_HANDLE_REGEX = Regex("^[a-z0-9._]{1,30}$")

    private const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    fun buildUserAgent(rawWebViewUa: String?, desktopMode: Boolean): String {
        if (desktopMode) {
            return DESKTOP_CHROME_UA
        }
        val base = rawWebViewUa?.trim().orEmpty()
        if (base.isEmpty()) {
            return "Mozilla/5.0 (Linux; Android 13; SM-G781B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        }
        return base
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace(Regex("\\bVersion/\\d+\\.\\d+\\s*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun isInstagramHost(host: String?): Boolean {
        val clean = host?.lowercase(Locale.US)?.trim().orEmpty()
        return clean == "instagram.com" || clean.endsWith(".instagram.com")
    }

    fun isAllowedInAppAuthOrIgHost(host: String?): Boolean {
        val clean = host?.lowercase(Locale.US)?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return clean == "instagram.com" ||
            clean.endsWith(".instagram.com") ||
            clean == "facebook.com" ||
            clean.endsWith(".facebook.com") ||
            clean == "fb.com" ||
            clean == "accounts.google.com"
    }

    private const val HEX_DIGITS = "0123456789ABCDEF"

    private fun isAsciiHex(ch: Char): Boolean {
        return (ch in '0'..'9') || (ch in 'a'..'f') || (ch in 'A'..'F')
    }

    private fun isSafeUnescapedUriChar(ch: Char): Boolean {
        return (ch in 'a'..'z') ||
            (ch in 'A'..'Z') ||
            (ch in '0'..'9') ||
            ch == '-' || ch == '.' || ch == '_' || ch == '~' ||
            ch == ':' || ch == '/' || ch == '?' || ch == '@' ||
            ch == '!' || ch == '$' || ch == '&' || ch == '\'' ||
            ch == '(' || ch == ')' || ch == '*' || ch == '+' ||
            ch == ',' || ch == ';' || ch == '='
    }

    private fun parseLenientUri(raw: String): URI? {
        try {
            return URI(raw)
        } catch (_: Exception) {
            // Fall through to RFC-3986 / browser-lenient percent-encoding for {}, |, [], spaces, etc.
        }
        return try {
            val sb = StringBuilder(raw.length + 16)
            var seenFragmentHash = false
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch == '%' && i + 2 < raw.length && isAsciiHex(raw[i + 1]) && isAsciiHex(raw[i + 2])) {
                    sb.append(ch).append(raw[i + 1]).append(raw[i + 2])
                    i += 3
                    continue
                }
                if (ch == '#' && !seenFragmentHash) {
                    seenFragmentHash = true
                    sb.append('#')
                    i += 1
                    continue
                }
                if (isSafeUnescapedUriChar(ch)) {
                    sb.append(ch)
                    i += 1
                    continue
                }
                val cp = Character.codePointAt(raw, i)
                val charCount = Character.charCount(cp)
                val bytes = String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8)
                for (b in bytes) {
                    val unsigned = b.toInt() and 0xFF
                    sb.append('%')
                    sb.append(HEX_DIGITS[unsigned ushr 4])
                    sb.append(HEX_DIGITS[unsigned and 0x0F])
                }
                i += charCount
            }
            URI(sb.toString())
        } catch (_: Exception) {
            null
        }
    }

    fun isStrictInstagramOrigin(urlOrOrigin: String?): Boolean {
        if (urlOrOrigin.isNullOrBlank()) return false
        val uri = parseLenientUri(urlOrOrigin.trim()) ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US)
        return scheme == "https" && (host == "www.instagram.com" || host == "instagram.com")
    }

    fun evaluateInstagramNavigation(rawUrl: String?): NavigationDecision {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return NavigationDecision.BlockExternalScheme
        }
        if (trimmed.equals("about:blank", ignoreCase = true)) {
            return NavigationDecision.AllowInWebView
        }

        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("intent://")) {
            return parseIntentUriDecision(trimmed)
        }
        if (lower.startsWith("instagram://")) {
            return parseInstagramSchemeDecision(trimmed)
        }

        val uri = parseLenientUri(trimmed) ?: return NavigationDecision.BlockExternalScheme

        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val host = uri.host?.lowercase(Locale.US).orEmpty()

        if (scheme == "http") {
            if (isInstagramHost(host)) {
                val targetHost = if (host == "instagram.com" || host == "www.instagram.com" || host == "m.instagram.com") {
                    "www.instagram.com"
                } else {
                    host
                }
                val path = normalizeInstagramMobileRedirectPath(uri.rawPath ?: "/")
                val querySuffix = if (!uri.rawQuery.isNullOrEmpty()) "?${uri.rawQuery}" else ""
                return NavigationDecision.RewriteToHttps("https://$targetHost$path$querySuffix")
            }
            // Plain-http external links (e.g. a bio link behind l.instagram.com) used to be blocked,
            // so tapping them silently did nothing. Hand them to the user's browser, which applies
            // its own insecure-site warnings; they never load inside the Instagram WebView.
            // Checks the authority: URI has no host for names with an underscore (my_shop.example.com).
            return if (!uri.rawAuthority.isNullOrEmpty()) {
                NavigationDecision.OpenExternalBrowser(trimmed)
            } else {
                NavigationDecision.BlockExternalScheme
            }
        }

        if (scheme != "https") {
            return NavigationDecision.BlockExternalScheme
        }

        if (isInstagramHost(host)) {
            val rawPath = uri.rawPath ?: "/"
            val normalizedPath = normalizeInstagramMobileRedirectPath(rawPath)
            val needsHostCanonicalization = host == "instagram.com" || host == "m.instagram.com"
            if (normalizedPath != rawPath || needsHostCanonicalization) {
                val querySuffix = if (!uri.rawQuery.isNullOrEmpty()) "?${uri.rawQuery}" else ""
                return NavigationDecision.RewriteToHttps("https://www.instagram.com$normalizedPath$querySuffix")
            }
            return NavigationDecision.AllowInWebView
        }

        if (isAllowedInAppAuthOrIgHost(host)) {
            return NavigationDecision.AllowInWebView
        }

        return NavigationDecision.OpenExternalBrowser(trimmed)
    }

    private fun normalizeInstagramMobileRedirectPath(rawPath: String): String {
        if (rawPath.startsWith("/_u/")) {
            val rest = rawPath.removePrefix("/_u/").trimStart('/')
            return if (rest.isEmpty()) "/" else "/$rest"
        }
        return rawPath.ifEmpty { "/" }
    }

    private fun parseIntentUriDecision(intentUrl: String): NavigationDecision {
        val fragmentIdx = intentUrl.indexOf("#Intent;")
        val beforeIntent = if (fragmentIdx >= 0) intentUrl.substring(0, fragmentIdx) else intentUrl
        val intentTail = if (fragmentIdx >= 0) intentUrl.substring(fragmentIdx + 8) else ""

        var declaredScheme = ""

        // 1. Check S.browser_fallback_url first and capture scheme=...
        for (token in intentTail.split(';')) {
            if (token.startsWith("scheme=", ignoreCase = true)) {
                declaredScheme = token.substringAfter('=').trim().lowercase(Locale.US)
            } else if (token.startsWith("S.browser_fallback_url=")) {
                val encoded = token.removePrefix("S.browser_fallback_url=")
                val decoded = try {
                    URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
                } catch (_: Exception) {
                    ""
                }
                if (decoded.isNotBlank()) {
                    val fallbackUri = parseLenientUri(decoded)
                    val fbScheme = fallbackUri?.scheme?.lowercase(Locale.US)
                    if (
                        fallbackUri != null &&
                        (fbScheme == "https" || fbScheme == "http") &&
                        isInstagramHost(fallbackUri.host)
                    ) {
                        val cleanPath = normalizeInstagramMobileRedirectPath(fallbackUri.rawPath ?: "/")
                        val q = if (!fallbackUri.rawQuery.isNullOrEmpty()) "?${fallbackUri.rawQuery}" else ""
                        return NavigationDecision.RewriteToHttps("https://www.instagram.com$cleanPath$q")
                    }
                }
            }
        }

        val authorityAndRest = if (beforeIntent.length >= 9 && beforeIntent.substring(0, 9).equals("intent://", ignoreCase = true)) {
            beforeIntent.substring(9)
        } else {
            beforeIntent
        }

        // 2. If intent declares scheme=instagram without a fallback URL, delegate to instagram:// handler
        if (declaredScheme == "instagram") {
            return parseInstagramSchemeDecision("instagram://$authorityAndRest")
        }

        // 3. Reconstruct https://www.instagram.com/... if authority is an Instagram web host
        if (declaredScheme.isNotEmpty() && declaredScheme != "https" && declaredScheme != "http") {
            return NavigationDecision.BlockExternalScheme
        }
        val candidateHttps = "https://$authorityAndRest"
        val parsed = parseLenientUri(candidateHttps) ?: return NavigationDecision.BlockExternalScheme
        return if (isInstagramHost(parsed.host)) {
            val cleanPath = normalizeInstagramMobileRedirectPath(parsed.rawPath ?: "/")
            val q = if (!parsed.rawQuery.isNullOrEmpty()) "?${parsed.rawQuery}" else ""
            NavigationDecision.RewriteToHttps("https://www.instagram.com$cleanPath$q")
        } else {
            NavigationDecision.BlockExternalScheme
        }
    }

    private fun parseInstagramSchemeDecision(igUrl: String): NavigationDecision {
        val uri = parseLenientUri(igUrl) ?: return NavigationDecision.BlockExternalScheme
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (host == "user" && !uri.rawQuery.isNullOrEmpty()) {
            for (pair in uri.rawQuery.split('&')) {
                val eqIdx = pair.indexOf('=')
                if (eqIdx <= 0) continue
                val key = pair.substring(0, eqIdx)
                val value = try {
                    URLDecoder.decode(pair.substring(eqIdx + 1), StandardCharsets.UTF_8.name())
                } catch (_: Exception) {
                    continue
                }
                    .trim()
                    .removePrefix("@")
                    .lowercase(Locale.US)
                if (key == "username" && USERNAME_HANDLE_REGEX.matches(value)) {
                    return NavigationDecision.RewriteToHttps("https://www.instagram.com/$value/")
                }
            }
        }
        return NavigationDecision.BlockExternalScheme
    }
}
