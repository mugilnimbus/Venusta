package com.venusta.server.dashboard

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal fun normalizeServerUrl(value: String): String {
    val normalized = value.trim().trimEnd('/')
    val uri = runCatching { URI(normalized) }.getOrElse { throw IllegalArgumentException("Enter a valid server address") }
    require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) {
        "Server address must be a private HTTPS origin"
    }
    return normalized
}

internal fun enrollmentDeepLink(serverUrl: String, inviteCode: String? = null): String = buildString {
    append("venusta://connect?server=")
    append(URLEncoder.encode(normalizeServerUrl(serverUrl), StandardCharsets.UTF_8.name()))
    inviteCode?.takeIf(String::isNotBlank)?.let {
        append("&invite=")
        append(URLEncoder.encode(it.trim().uppercase(), StandardCharsets.UTF_8.name()))
    }
}

internal fun qrSvg(value: String): String {
    val matrix = QRCodeWriter().encode(
        value,
        BarcodeFormat.QR_CODE,
        0,
        0,
        mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    )
    val path = buildString {
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) append("M$x $y" + "h1v1h-1z")
        }
    }
    return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${matrix.width} ${matrix.height}" shape-rendering="crispEdges" role="img" aria-label="Venusta enrollment QR code"><rect width="100%" height="100%" fill="#ffffff"/><path d="$path" fill="#2e1065"/></svg>"""
}
