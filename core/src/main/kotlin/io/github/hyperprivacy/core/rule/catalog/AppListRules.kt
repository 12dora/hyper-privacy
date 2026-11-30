package io.github.hyperprivacy.core.rule.catalog

import io.github.hyperprivacy.core.rule.Category
import io.github.hyperprivacy.core.rule.MethodPattern
import io.github.hyperprivacy.core.rule.MethodShape
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.rule.RulePayload
import io.github.hyperprivacy.core.rule.Text
import io.github.hyperprivacy.core.rule.UrlPrefix

/** Installed-app list, app activity and usage-time uploads. */
internal val appListRules: List<Rule> = listOf(
    Rule(
        id = "market.app-active",
        packages = setOf("com.xiaomi.market"),
        title = Text("应用激活上报", "App activation reports"),
        summary = Text("阻止上报应用安装与启动", "Block app install and launch reports"),
        payload = RulePayload.Urls(
            listOf(
                UrlPrefix("app.market.xiaomi.com", "/apm/statistics/"),
                UrlPrefix("api-external.g.mi.com", "/contentapi/external/tencentpredownload/datareport"),
            ),
        ),
        category = Category.APP_LIST,
        evidence = "jadx market: AppActiveStatService -> MARKET_URL_BASE+statistics/appactive (packageName, " +
            "versionCode, installer, channel, activeTime, firstInstallTime, apkHash, ref); " +
            "/apm/statistics/checkdatauser; tencentpredownload/datareport. Store browsing, download and update APIs " +
            "untouched",
    ),
    Rule(
        id = "xmsf.app-active",
        packages = setOf("com.xiaomi.xmsf"),
        title = Text("服务框架激活统计", "Framework activation stats"),
        summary = Text("阻止上报应用激活记录", "Block app activation records"),
        payload = RulePayload.Urls(listOf(UrlPrefix("api.xmpush.xiaomi.com", "/xmsf/stats/"))),
        category = Category.APP_LIST,
        evidence = "jadx xmsf de.f (ActivationUploadHelper): api.xmpush.xiaomi.com/xmsf/stats/app/active with " +
            "active_infos (package, traceId, activeId, caller, pageName). Push registration/delivery untouched",
    ),
    Rule(
        id = "assistant.app-sync",
        packages = setOf("com.miui.personalassistant"),
        title = Text("应用列表同步", "Installed-app sync"),
        summary = Text("阻止上传已安装应用列表", "Block installed-app list uploads"),
        payload = RulePayload.Urls(listOf(UrlPrefix("store.assistant.miui.com", "/component/store/syncAppInfo"))),
        category = Category.APP_LIST,
        evidence = "jadx personalassistant: PickerRequestService @POST component/store/syncAppInfo, body = " +
            "compressed list of every installed package + versionCode + firstInstallTime (EVENT_FULL/INSTALL/" +
            "UNINSTALL/UPGRADE); observed traffic: store.assistant.miui.com x7. Widget store browsing untouched",
        impact = Text("新装应用的小部件推荐可能缺失", "New apps may lack widget suggestions"),
        highRisk = true,
    ),
    Rule(
        id = "securitycenter.cloud-scan",
        packages = setOf("com.miui.guardprovider", "com.miui.securitycenter"),
        title = Text("云查杀上传", "Cloud scan uploads"),
        summary = Text("阻止上传应用特征", "Block app fingerprint uploads"),
        payload = RulePayload.Domains(listOf("virus-engine.sec.miui.com")),
        category = Category.APP_LIST,
        evidence = "observed traffic: guardprovider -> virus-engine.sec.miui.com x15; jadx securitycenter " +
            "virus-engine.sec.miui.com/risk/scan, /risk/issueGrade",
        defaultOn = false,
        impact = Text("云查杀不可用", "Cloud virus scan unavailable"),
    ),
    Rule(
        id = "vipaccount.usage-upload",
        packages = setOf("com.xiaomi.vipaccount"),
        title = Text("使用记录上传", "Usage record uploads"),
        summary = Text("阻止上传应用使用记录", "Block app-usage record uploads"),
        payload = RulePayload.Urls(listOf(UrlPrefix("api.vip.miui.com", "/user/batchuploadappdata"))),
        category = Category.APP_LIST,
        evidence = "jadx vipaccount: VipProtocolConfig USAGE_BATCH_UPLOAD POST /user/batchuploadappdata (eventid, " +
            "statisticstask), RecorderController UsageRecord; observed traffic: api.vip.miui.com x20",
        impact = Text("社区成长任务无法完成", "Community tasks cannot complete"),
        highRisk = true,
    ),
    Rule(
        id = "guard.apk-collect",
        packages = setOf("com.miui.guardprovider"),
        title = Text("远程 APK 收集", "Remote APK collection"),
        summary = Text("阻止上传本机应用安装包", "Blocks uploads of installed APKs"),
        payload = RulePayload.Method(
            className = "com.miui.guardprovider.action.impl.CollectPackagesAction",
            method = MethodPattern.parse("*"),
            allowNullReturn = true,
            params = listOf("android.content.Context", "java.lang.Object"),
            returns = MethodShape.OBFUSCATED,
        ),
        category = Category.APP_LIST,
        evidence = "dex: a server-triggered push action collects installed packages and uploads the full APK " +
            "and certificates to a server-supplied address; the collection action is stopped in the app, " +
            "without affecting the other security features",
    ),
    Rule(
        id = "guard.app-detect",
        packages = setOf("com.miui.guardprovider"),
        title = Text("应用云检测", "Cloud app check"),
        summary = Text("阻止上传已装应用列表", "Blocks installed app list uploads"),
        payload = RulePayload.Urls(listOf(UrlPrefix("flash.sec.miui.com", "/detect/app"))),
        category = Category.APP_LIST,
        evidence = "dex: guardprovider POST https://flash.sec.miui.com/detect/app with uuid, OS and every " +
            "non-system package with version, signature MD5 and app name (security cloud app check after AV updates)",
        impact = Text("云端应用风险识别不可用", "Cloud app risk check unavailable"),
        highRisk = true,
    ),
    Rule(
        id = "joyose.game-list",
        packages = setOf("com.xiaomi.joyose"),
        title = Text("游戏应用识别", "Game app lookup"),
        summary = Text("阻止上传新装应用包名", "Block uploading new app package names"),
        payload = RulePayload.Urls(
            listOf(
                UrlPrefix("adv.sec.miui.com", "/game/pkg"),
                UrlPrefix("adv.sec.miui.com", "/game/popGames"),
                UrlPrefix("gtglobal.intl.miui.com", "/game/pkg"),
            ),
        ),
        category = Category.APP_LIST,
        evidence = "jadx joyose y.j (GameRecognizer): r(int[]) joins f4829u fragments into https://adv.sec.miui.com/" +
            "game/pkg (f4826r), https://gtglobal.intl.miui.com/game/pkg (f4827s, international builds) and " +
            "https://adv.sec.miui.com/game/popGames (f4828t); E() POSTs pkgs=<newly installed third-party " +
            "packages>&r=<region>&from=joyose after PACKAGE_ADDED, F() is HttpURLConnection POST; games listed in " +
            "odm/etc/game_recognize_list.json and cloud config are recognised locally (t())",
        impact = Text("游戏加速可能识别不到新装游戏", "Game Turbo may miss new games"),
        highRisk = true,
    ),
)
