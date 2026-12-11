package com.camoufox.browser.fingerprint

/**
 * Static desktop identities, matching what Camoufox's fpgen draws for
 * Firefox 159 on each desktop OS. Values are fixed per preset — the same
 * rule Camoufox applies per launch — and are consumed by the bundled
 * content script, which selects the preset synchronously from the
 * natively-applied User-Agent.
 *
 * Sources: the Camoufox feature tables (daijro/camoufox README) and the
 * property schema in browser/settings/properties.json.
 */
object IdentityPresets {

    data class DesktopIdentity(
        val userAgent: String,
        val appVersion: String,
        val platform: String,
        val oscpu: String,
        val hardwareConcurrency: Int,
        val maxTouchPoints: Int,
        val screenWidth: Int,
        val screenHeight: Int,
        val availWidth: Int,
        val availHeight: Int,
        val colorDepth: Int,
        val devicePixelRatio: Double,
        val outerWidth: Int,
        val outerHeight: Int,
        val webglVendor: String,
        val webglRenderer: String,
        val webglUnmaskedVendor: String,
        val webglUnmaskedRenderer: String,
        val audioSampleRate: Int,
        val audioMaxChannels: Int,
        val audioOutputLatency: Double,
        val timezone: String,
        val language: String,
        val languages: List<String>,
    )

    const val FF = "159"

    val WINDOWS = DesktopIdentity(
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:$FF.0) Gecko/20100101 Firefox/$FF.0",
        appVersion = "5.0 (Windows)",
        platform = "Win32",
        oscpu = "Windows NT 10.0; Win64; x64",
        hardwareConcurrency = 8,
        maxTouchPoints = 0,
        screenWidth = 1920,
        screenHeight = 1080,
        availWidth = 1920,
        availHeight = 1040,
        colorDepth = 24,
        devicePixelRatio = 1.0,
        outerWidth = 1920,
        outerHeight = 1080,
        webglVendor = "Google Inc. (Intel)",
        webglRenderer = "ANGLE (Intel, Intel(R) UHD Graphics 630 Direct3D11 vs_5_0 ps_5_0, D3D11)",
        webglUnmaskedVendor = "Intel Inc.",
        webglUnmaskedRenderer = "Intel(R) UHD Graphics 630",
        audioSampleRate = 44100,
        audioMaxChannels = 2,
        audioOutputLatency = 0.02,
        timezone = "America/New_York",
        language = "en-US",
        languages = listOf("en-US", "en"),
    )

    val MACOS = DesktopIdentity(
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:$FF.0) Gecko/20100101 Firefox/$FF.0",
        appVersion = "5.0 (Macintosh)",
        platform = "MacIntel",
        oscpu = "Intel Mac OS X 10.15",
        hardwareConcurrency = 8,
        maxTouchPoints = 0,
        screenWidth = 1440,
        screenHeight = 900,
        availWidth = 1440,
        availHeight = 877,
        colorDepth = 30,
        devicePixelRatio = 2.0,
        outerWidth = 1440,
        outerHeight = 900,
        webglVendor = "Apple Inc.",
        webglRenderer = "Apple M1",
        webglUnmaskedVendor = "Apple Inc.",
        webglUnmaskedRenderer = "Apple M1",
        audioSampleRate = 48000,
        audioMaxChannels = 2,
        audioOutputLatency = 0.01,
        timezone = "America/Los_Angeles",
        language = "en-US",
        languages = listOf("en-US", "en"),
    )

    val LINUX = DesktopIdentity(
        userAgent = "Mozilla/5.0 (X11; Linux x86_64; rv:$FF.0) Gecko/20100101 Firefox/$FF.0",
        appVersion = "5.0 (X11)",
        platform = "Linux x86_64",
        oscpu = "Linux x86_64",
        hardwareConcurrency = 8,
        maxTouchPoints = 0,
        screenWidth = 1920,
        screenHeight = 1080,
        availWidth = 1920,
        availHeight = 1040,
        colorDepth = 24,
        devicePixelRatio = 1.0,
        outerWidth = 1920,
        outerHeight = 1080,
        webglVendor = "Mozilla",
        webglRenderer = "llvmpipe (LLVM 15.0.7, 256 bits)",
        webglUnmaskedVendor = "Mesa",
        webglUnmaskedRenderer = "llvmpipe (LLVM 15.0.7, 256 bits)",
        audioSampleRate = 44100,
        audioMaxChannels = 2,
        audioOutputLatency = 0.02,
        timezone = "Europe/Berlin",
        language = "en-US",
        languages = listOf("en-US", "en"),
    )

    fun forPreset(preset: FingerprintSettings.DesktopPreset): DesktopIdentity = when (preset) {
        FingerprintSettings.DesktopPreset.WINDOWS -> WINDOWS
        FingerprintSettings.DesktopPreset.MACOS -> MACOS
        FingerprintSettings.DesktopPreset.LINUX -> LINUX
    }
}
