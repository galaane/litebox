package ai.id.vasperalabs.litebox.core.webview

import uniffi.litebox_core.UserAgentResolution

/** Hardened JavaScript polyfills, bridge injection snippets, and RFC 8259 quoting helpers. */
object JsInjectionScripts {
    /** Fallback Chrome major version used when WebView's default UA lacks a `Chrome/<major>.` token. */
    const val DEFAULT_CHROME_MAJOR_VERSION: String = "131"

    /** Polyfill mapping `navigator.clipboard.writeText` to `document.execCommand("copy")`. */
    val CLIPBOARD_POLYFILL_JS: String = """
        function writeText(str) {
          return new Promise(function(resolve, reject) {
            var success = false;
            function listener(e) {
              e.clipboardData.setData("text/plain", str);
              e.preventDefault();
              success = true;
            }
            document.addEventListener("copy", listener);
            document.execCommand("copy");
            document.removeEventListener("copy", listener);
            success ? resolve() : reject();
          });
        }
        if (!window.navigator.clipboard) {
          window.navigator.clipboard = {};
        }
        window.navigator.clipboard.writeText = writeText;
    """.trimIndent()

    /** Polyfill routing `window.print()` to the `"printing"` `@JavascriptInterface`. */
    const val WINDOW_PRINT_POLYFILL_JS: String =
        "window.print=function(){printing&&printing.print&&printing.print()};"

    /** Script sending the active URL and outer HTML to the `"pageSrc"` `@JavascriptInterface`. */
    const val PAGE_SOURCE_SCRIPT_JS: String =
        "pageSrc&&pageSrc.srcReady&&pageSrc.srcReady(window.location.href,document.documentElement.outerHTML)"

    /** Pre-wrapped IIFE variant of [CLIPBOARD_POLYFILL_JS] for repeated page injections. */
    val CLIPBOARD_POLYFILL_IIFE_JS: String = wrapIife(CLIPBOARD_POLYFILL_JS)

    /** Pre-wrapped IIFE variant of [WINDOW_PRINT_POLYFILL_JS] for repeated page injections. */
    val WINDOW_PRINT_POLYFILL_IIFE_JS: String = wrapIife(WINDOW_PRINT_POLYFILL_JS)

    /** Pre-wrapped IIFE variant of [PAGE_SOURCE_SCRIPT_JS] for `onPageFinished` extraction. */
    val PAGE_SOURCE_SCRIPT_IIFE_JS: String = wrapIife(PAGE_SOURCE_SCRIPT_JS)

    /** Wraps [scriptBody] inside an immediately invoked function expression, ending on a fresh line so trailing comments cannot comment out `})();`. */
    fun wrapIife(scriptBody: String): String = "(function(){$scriptBody\n})();"

    /** Escapes [value] as an RFC 8259 double-quoted string safe for JS evaluation without `org.json`. */
    fun quoteJsString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\'' -> append("\\u0027")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '<' -> append("\\u003C")
                '>' -> append("\\u003E")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> {
                    if (ch.code < 0x20) {
                        append("\\u")
                        append(ch.code.toString(16).uppercase().padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

    /** Validates a `blob:` URL and [requestToken], returning an IIFE script passing [requestToken] as 3rd arg, or `null`. */
    fun buildBlobDownloadScript(blobUrl: String, requestToken: String): String? {
        if (blobUrl.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return null
        }
        val trimmedUrl = blobUrl.trim()
        if (!trimmedUrl.startsWith("blob:", ignoreCase = true) || trimmedUrl.length <= "blob:".length) {
            return null
        }
        if (requestToken.isBlank() || requestToken.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return null
        }
        val trimmedToken = requestToken.trim()
        val quotedUrl = quoteJsString(trimmedUrl)
        val quotedToken = quoteJsString(trimmedToken)
        val body = """
            function initiateBlobDownload(blobUrl, requestToken) {
              var xhr = new XMLHttpRequest();
              xhr.open('GET', blobUrl, true);
              xhr.responseType = 'blob';
              xhr.onerror = function() {};
              xhr.onload = function() {
                if (this.status !== 200 || !this.response) {
                  return;
                }
                var reader = new FileReader();
                reader.onerror = function() {};
                reader.onloadend = function() {
                  if (typeof reader.result === 'string' && window.blobdownloader && window.blobdownloader.onReceiveBlobContents) {
                    window.blobdownloader.onReceiveBlobContents(blobUrl, reader.result, requestToken);
                  }
                };
                reader.readAsDataURL(this.response);
              };
              xhr.send();
            }
            initiateBlobDownload($quotedUrl, $quotedToken);
        """.trimIndent()
        return wrapIife(body)
    }

    /** Extracts the Chrome major version token from [defaultUserAgent], falling back to [DEFAULT_CHROME_MAJOR_VERSION]. */
    fun extractChromeMajorVersion(defaultUserAgent: String?): String {
        if (defaultUserAgent.isNullOrBlank()) {
            return DEFAULT_CHROME_MAJOR_VERSION
        }
        val marker = "Chrome/"
        var searchFrom = 0
        while (searchFrom < defaultUserAgent.length) {
            val idx = defaultUserAgent.indexOf(marker, startIndex = searchFrom)
            if (idx < 0) break
            var cursor = idx + marker.length
            val digitsStart = cursor
            while (cursor < defaultUserAgent.length && defaultUserAgent[cursor] in '0'..'9') {
                cursor++
            }
            if (cursor > digitsStart && cursor < defaultUserAgent.length && defaultUserAgent[cursor] == '.') {
                return defaultUserAgent.substring(digitsStart, cursor)
            }
            searchFrom = idx + marker.length
        }
        return DEFAULT_CHROME_MAJOR_VERSION
    }

    /**
     * Builds a compact document-start JS script aligning `Navigator.prototype` with [resolution],
     * or returns `null` when default Android Chrome Mobile requires zero JS patching.
     */
    fun buildNavigatorSyncScript(resolution: UserAgentResolution): String? {
        if (!resolution.needsJsSync) return null
        return buildString {
            append("(function(){\"use strict\";")
            append("var proto=typeof Navigator!==\"undefined\"?Navigator.prototype:Object.getPrototypeOf(navigator);")
            append("if(!proto){return;}")
            if (resolution.jsPlatform.isNotEmpty()) {
                appendDefinedGetter(
                    property = "platform",
                    jsValueExpression = quoteJsString(resolution.jsPlatform),
                    enumerable = true,
                )
            }
            appendDefinedGetter(
                property = "vendor",
                jsValueExpression = quoteJsString(resolution.jsVendor),
                enumerable = true,
            )
            appendDefinedGetter(
                property = "maxTouchPoints",
                jsValueExpression = resolution.jsMaxTouchPoints.toString(),
                enumerable = true,
            )
            if (resolution.hideUserAgentData) {
                append("try{delete proto.userAgentData;}catch(_){}")
                append("if(\"userAgentData\" in navigator){")
                appendDefinedGetter(
                    property = "userAgentData",
                    jsValueExpression = "undefined",
                    enumerable = false,
                )
                append("}")
            }
            append("})();")
        }
    }

    private fun StringBuilder.appendDefinedGetter(
        property: String,
        jsValueExpression: String,
        enumerable: Boolean,
    ) {
        append("try{Object.defineProperty(proto,")
        append(quoteJsString(property))
        append(",{get:function(){return ")
        append(jsValueExpression)
        append(";},configurable:true,enumerable:")
        append(enumerable)
        append("});}catch(_){}")
    }
}
