#include <jni.h>
#include <string>
#include <unordered_set>
#include <vector>
#include <algorithm>
#include <cctype>
#include <mutex>

namespace {

std::mutex g_mutex;
std::unordered_set<std::string> g_blocked_domains;
std::vector<std::string> g_url_patterns;
bool g_initialized = false;

static inline std::string toLowerAscii(const std::string& input) {
    std::string out;
    out.reserve(input.size());
    for (unsigned char c : input) {
        out.push_back(static_cast<char>(std::tolower(c)));
    }
    return out;
}

static inline std::string trimAscii(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && std::isspace(static_cast<unsigned char>(s[start]))) ++start;
    size_t end = s.size();
    while (end > start && std::isspace(static_cast<unsigned char>(s[end - 1]))) --end;
    return s.substr(start, end - start);
}

static void initDefaultRulesLocked() {
    if (g_initialized) return;

    const char* defaultDomains[] = {
        // Major Ad Networks, Trackers & Popunder/Redirect Networks
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "ads.youtube.com",
        "adnxs.com",
        "adsrvr.org",
        "adroll.com",
        "amazon-adsystem.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "casalemedia.com",
        "indexww.com",
        "smartadserver.com",
        "moatads.com",
        "scorecardresearch.com",
        "quantserve.com",
        "serving-sys.com",
        "advertising.com",
        "bidswitch.net",
        "sharethrough.com",
        "mediavine.com",
        "adthrive.com",
        "ezoic.net",
        "mgid.com",
        "revcontent.com",
        "propellerads.com",
        "propellerclick.com",
        "popads.net",
        "popcash.net",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.net",
        "adsterra.com",
        "adcash.com",
        "hilltopads.net",
        "clickadu.com",
        "monetag.com",
        "onclickalgo.com",
        "onclickmax.com",
        "onclicktop.com",
        "a-ads.com",
        "pyppo.com",
        "turgiredioxan.shop",
        "dwerfydipiso.cyou",
        "alwingulla.com",
        "go.onclasrv.com",
        "deloplen.com",
        "whos.amung.us",
        "tsyndicate.com",
        "realsrv.com",
        "exdynsrv.com",
        "betterbanners.org",
        "adskeeper.co.uk",
        "adskeeper.com",
        "trafficstars.com",
        "traffichunt.com",
        "zeroredirect1.com",
        "zeroredirect2.com",
        "admaven.com",
        "dolohen.com",
        "pushame.com",
        "pushwhy.com",
        "pushno.com",
        "pushub.net",
        "izooto.com",
        "onesignal.com",
        "gravitec.net",
        "webpushs.com",
        "unityads.unity3d.com",
        "applovin.com",
        "vungle.com",
        "chartboost.com",
        "inmobi.com",
        "mopub.com",
        "flurry.com",
        "appsflyer.com",
        "adjust.com",
        "branch.io",
        "mixpanel.com",
        "hotjar.com",
        "fullstory.com",
        "clarity.ms",
        "omtrdc.net",
        "2o7.net",
        "krxd.net",
        "bluekai.com",
        "demdex.net",
        "rlcdn.com",
        "tapad.com",
        "addthis.com",
        "sharethis.com",
        "ads.twitter.com",
        "ads.tiktok.com",
        "analytics.tiktok.com",
        "pixel.facebook.com",
        "an.facebook.com",
        "ads.yahoo.com",
        "analytics.yahoo.com",
        "ads.linkedin.com",
        "px.ads.linkedin.com",
        "ads.pinterest.com",
        "ct.pinterest.com",
        "bat.bing.com",
        "ad.doubleclick.net",
        "stats.g.doubleclick.net",
        "cm.g.doubleclick.net",
        "securepubads.g.doubleclick.net",
        "partner.googleadservices.com",
        "fundingchoicesmessages.google.com",
        "syndication.realsrv.com",
        "syndication.exdynsrv.com",
        "acscdn.com",
        "dtscout.com",
        "highperformanceformat.com",
        "effectivegatecpm.com",
        "profitabledisplaynetwork.com",
        "topcreativeformat.com"
    };

    for (const char* d : defaultDomains) {
        g_blocked_domains.insert(d);
    }

    const char* patterns[] = {
        "/pagead/",
        "/ads/ga-audiences",
        "/adserver/",
        "/adservice/",
        "/doubleclick/",
        "/popunder",
        "/popads",
        "/afu.php",
        "/advert.",
        "/banners/ad",
        "googlesyndication.com/pagead",
        "doubleclick.net/gampad",
        "ad_status.js",
        "show_ads.js",
        "adsbygoogle.js",
        "popunder.js",
        "antiadblock"
    };

    for (const char* p : patterns) {
        g_url_patterns.emplace_back(p);
    }

    g_initialized = true;
}

static bool isDomainBlockedLocked(const std::string& host) {
    if (host.empty()) return false;
    if (g_blocked_domains.find(host) != g_blocked_domains.end()) {
        return true;
    }
    size_t pos = host.find('.');
    while (pos != std::string::npos && pos + 1 < host.size()) {
        std::string sub = host.substr(pos + 1);
        if (g_blocked_domains.find(sub) != g_blocked_domains.end()) {
            return true;
        }
        pos = host.find('.', pos + 1);
    }
    return false;
}

static std::string extractHost(const std::string& lowerUrl) {
    size_t schemeEnd = lowerUrl.find("://");
    size_t hostStart = (schemeEnd == std::string::npos) ? 0 : schemeEnd + 3;
    size_t hostEnd = lowerUrl.find_first_of(":/?#", hostStart);
    if (hostEnd == std::string::npos) {
        return lowerUrl.substr(hostStart);
    }
    return lowerUrl.substr(hostStart, hostEnd - hostStart);
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_zero_browser_adblock_NativeAdBlocker_nativeInit(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    initDefaultRulesLocked();
}

JNIEXPORT void JNICALL
Java_com_zero_browser_adblock_NativeAdBlocker_nativeAddDomains(
        JNIEnv* env, jobject /*thiz*/, jobjectArray domains) {
    if (domains == nullptr) return;
    std::lock_guard<std::mutex> lock(g_mutex);
    initDefaultRulesLocked();

    jsize len = env->GetArrayLength(domains);
    g_blocked_domains.reserve(g_blocked_domains.size() + static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        auto jstr = static_cast<jstring>(env->GetObjectArrayElement(domains, i));
        if (jstr == nullptr) continue;
        const char* chars = env->GetStringUTFChars(jstr, nullptr);
        if (chars != nullptr) {
            std::string d = trimAscii(toLowerAscii(chars));
            if (!d.empty() && d[0] != '#' && d[0] != '!' && d.find('.') != std::string::npos) {
                g_blocked_domains.insert(std::move(d));
            }
            env->ReleaseStringUTFChars(jstr, chars);
        }
        env->DeleteLocalRef(jstr);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_zero_browser_adblock_NativeAdBlocker_nativeShouldBlock(
        JNIEnv* env, jobject /*thiz*/, jstring jurl, jstring jpageHost) {
    if (jurl == nullptr) return JNI_FALSE;

    const char* urlChars = env->GetStringUTFChars(jurl, nullptr);
    if (urlChars == nullptr) return JNI_FALSE;
    std::string lowerUrl = toLowerAscii(urlChars);
    env->ReleaseStringUTFChars(jurl, urlChars);

    std::string pageHost;
    if (jpageHost != nullptr) {
        const char* pageChars = env->GetStringUTFChars(jpageHost, nullptr);
        if (pageChars != nullptr) {
            pageHost = toLowerAscii(pageChars);
            env->ReleaseStringUTFChars(jpageHost, pageChars);
        }
    }

    std::string reqHost = extractHost(lowerUrl);

    // Protect main page's own first-party host unless it explicitly hits a hard ad redirect pattern like /afu.php
    bool sameHost = (!pageHost.empty() && reqHost == pageHost);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) {
        initDefaultRulesLocked();
    }

    if (!sameHost && isDomainBlockedLocked(reqHost)) {
        return JNI_TRUE;
    }

    for (const auto& pat : g_url_patterns) {
        if (lowerUrl.find(pat) != std::string::npos) {
            return JNI_TRUE;
        }
    }

    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_zero_browser_adblock_NativeAdBlocker_nativeRuleCount(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) {
        initDefaultRulesLocked();
    }
    return static_cast<jint>(g_blocked_domains.size() + g_url_patterns.size());
}

} // extern "C"
