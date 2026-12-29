package com.hwalux.launcher

import android.content.pm.ApplicationInfo

/**
 * Agrupa apps por categoría sin conexión: primero por palabras del paquete o del nombre y,
 * si no hay coincidencia, por la categoría que la propia app declara.
 */
object AppSorter {
    const val OTHER = "Otras"

    /** Aperturas (con desgaste) a partir de las que manda el uso real y no la lista. */
    private const val USED = 2.5f

    /**
     * Primera página cuando aún no hay datos de uso: una app de cada tipo, por orden de
     * importancia. De cada línea entra solo la primera que esté instalada.
     */
    private val ESSENTIAL = listOf(
        "com.whatsapp org.telegram.messenger",
        "com.huawei.photos com.google.android.apps.photos",
        "com.google.android.apps.maps com.huawei.maps.app com.waze",
        "com.google.android.gm com.microsoft.office.outlook com.huawei.email",
        "com.google.android.youtube app.revanced.android.youtube",
        "com.spotify.music com.apple.android.music com.google.android.apps.youtube.music com.huawei.music",
        "com.instagram.android com.facebook.katana com.zhiliaoapp.musically",
        "com.huawei.calendar com.google.android.calendar com.android.calendar",
        "com.openai.chatgpt com.anthropic.claude com.google.android.apps.bard",
        "com.bancomer.mbanking com.nu.production com.santander.app com.mercadopago.wallet com.paypal.android.p2pmobile",
        "com.ubercab com.didiglobal.passenger",
        "com.android.settings",
        "com.mercadolibre com.amazon.mShop.android.shopping",
        "com.huawei.deskclock com.google.android.deskclock com.android.deskclock",
        "com.huawei.notepad com.google.android.keep",
        "com.huawei.filemanager",
        "com.netflix.mediaclient com.disney.disneyplus",
        "com.facebook.katana com.reddit.frontpage",
        "com.huawei.calculator com.android.calculator2",
        "com.huawei.appmarket com.android.vending",
    ).map { l -> l.split(' ') }

    /** Se abre lo bastante como para fiarse. */
    fun used(score: Float?) = (score ?: 0f) >= USED

    /** Hasta [max] apps para la primera página: primero las más usadas y después las esenciales. */
    fun relevant(apps: List<AppInfo>, dock: List<AppInfo>, scores: Map<String, Float>, max: Int): List<AppInfo> {
        val used = ArrayList<AppInfo>()
        for (a in apps) if ((scores[a.key] ?: 0f) >= USED) used.add(a)
        used.sortWith(Comparator { x, y -> (scores[y.key] ?: 0f).compareTo(scores[x.key] ?: 0f) })
        val out = ArrayList<AppInfo>()
        for (a in used) if (out.size < max) out.add(a)
        val shown = HashSet<String>()
        for (a in out) shown.add(a.component.packageName)
        for (a in dock) shown.add(a.component.packageName)
        for (slot in ESSENTIAL) {
            if (out.size >= max) break
            if (slot.any { p -> p in shown }) continue
            val pick = slot.firstNotNullOfOrNull { p -> apps.firstOrNull { a -> a.component.packageName == p } } ?: continue
            out.add(pick); shown.add(pick.component.packageName)
        }
        return out
    }

    /**
     * Por orden de prioridad. Una palabra coincide si es una parte completa del paquete o del
     * nombre; con 6 letras o más basta con que aparezca dentro.
     */
    private val RULES = listOf(
        "IA" to "openai anthropic claude chatgpt gemini bard grok copilot perplexity deepseek hiassistant circletosearch",
        "Finanzas" to "cashloan mbanking bancomer bbva santander banorte banamex banregio bancoppel hsbc scotiabank banco bank nu paypal revolut wallet spinplus dolarapp payclip clip pagosdigitales sivale mercadopago stori klar hey binance bitso coinbase finanzas chase wellsfargo citi capitalone venmo cashapp zelle monzo",
        "Comida" to "grability rappi dominos pepesburger nespresso ubereats eats food pizza burger starbucks mcdonalds didi.global.customer restaurante comida restaurant grocery doordash instacart",
        "Casa" to "smarthome starlink generalcomp smartaudio remotecontroller stella alexa tuya",
        "Comunicación" to "whatsapp telegram orca messenger mms messaging beeper signal discord viber line skype tencent.mm dialer contacts meetime dynamite email gm mail messages",
        "Redes sociales" to "facebook instagram katana barcelona twitter reddit musically tiktok linkedin snapchat pinterest threads tumblr mastodon bluesky",
        "Música" to "spotify mp3 music musicapp shazam deezer tidal soundcloud podcast podcasts",
        "Juegos" to "playstation remoteplay psxandroid xbox steam games gamebox gameassistant juggle snail",
        "Video" to "netflix avod crunchyroll atve wbd youtube disney disneyplus hbomax himovie videolan videoplayer twitch playdoit plex snaptube",
        "Compras" to "mshop aliexpress einnovation temu zzkko shein mercadolibre liverpool coppel sears walmart samsclub costco ebay shopping tienda etsy bestbuy shop",
        "Viajes" to "ubercab didiglobal waze maps vivaaerobus volaris aeromexico airbnb booking cabify moovit flight vuelos expedia lyft hotels travel flights",
        "Salud" to "health fitness anytimefitness imsspublico imss strava gym salud workout",
        "Trabajo" to "slack teams jira atlassian clickup moffice office zoom docs calendar notepad notion trello com.github. davdroid drive outlook asana keep notas notes",
        "Apariencia" to "thememanager wallpaper zedge kustom widget widgets iconpack mtisland zfont zfont2 swiftkey inputmethod keyboard launcher",
        "Fotos" to "photos camera gallery lrmobile lightroom snapseed lvoverseas videoeditor stickerly picsart canva photo fotos",
        "Internet" to "chrome browser firefox opera searchbox hwsearch",
        "Tiendas" to "appmarket vending aurora fdroid gbox revanced",
        "Servicios" to "cfecontigo cfe bait stk telcel telmex gob sat verizon tmobile vodafone",
        "Lectura" to "bible hwread reader kindle news noticias books",
        "Herramientas" to "com.android.settings calculator compass deskclock clock filemanager documentsui hidisk files archivos rar rarlab termux shizuku authenticator hwouc clone hisuite soundrecorder systemmanager findmyphone phoneservice tipsove mirror measure gms multiscreenshot weather totemweather flud vpn",
    ).map { (name, words) -> Pair(name, words.split(' ')) }

    private val order = RULES.map { r -> r.first } + OTHER

    /** Las categorías se nombran en español por dentro; en otro idioma se muestran así. */
    private val EN = mapOf("IA" to "AI", "Finanzas" to "Finance", "Comida" to "Food", "Casa" to "Home", "Comunicación" to "Communication",
        "Redes sociales" to "Social", "Música" to "Music", "Juegos" to "Games", "Video" to "Video", "Compras" to "Shopping",
        "Viajes" to "Travel", "Salud" to "Health", "Trabajo" to "Work", "Apariencia" to "Look & feel", "Fotos" to "Photos",
        "Internet" to "Internet", "Tiendas" to "Stores", "Servicios" to "Services", "Lectura" to "Reading", "Herramientas" to "Tools", OTHER to "Other")
    private fun shown(name: String) = if (Lang.es) name else EN[name] ?: name

    /** Nombre de la carpeta que le toca, en el idioma de la app. */
    fun categoryOf(app: AppInfo): String = shown(category(app))

    private fun category(app: AppInfo): String {
        val pkg = app.component.packageName
        val text = (pkg + " " + app.label).lowercase()
        val parts = HashSet<String>()
        val cur = StringBuilder()
        for (ch in text) if (ch.isLetterOrDigit()) cur.append(ch) else if (cur.isNotEmpty()) { parts.add(cur.toString()); cur.setLength(0) }
        if (cur.isNotEmpty()) parts.add(cur.toString())
        if (app.category == ApplicationInfo.CATEGORY_GAME) return "Juegos"
        for ((name, words) in RULES) for (w in words) if (parts.contains(w) || w.length >= 6 && text.contains(w)) return name
        return when (app.category) {
            ApplicationInfo.CATEGORY_AUDIO -> "Música"
            ApplicationInfo.CATEGORY_VIDEO -> "Video"
            ApplicationInfo.CATEGORY_IMAGE -> "Fotos"
            ApplicationInfo.CATEGORY_SOCIAL -> "Redes sociales"
            ApplicationInfo.CATEGORY_NEWS -> "Lectura"
            ApplicationInfo.CATEGORY_MAPS -> "Viajes"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Trabajo"
            else -> if (pkg.startsWith("com.huawei.") || pkg.startsWith("com.android.")) "Herramientas" else OTHER
        }
    }

    /** Grupos en el orden en que conviene verlos. */
    fun group(apps: List<AppInfo>): LinkedHashMap<String, ArrayList<AppInfo>> {
        val by = HashMap<String, ArrayList<AppInfo>>()
        for (a in apps) by.getOrPut(category(a)) { ArrayList() }.add(a)
        val out = LinkedHashMap<String, ArrayList<AppInfo>>()
        for (name in order) by[name]?.let { l -> out[shown(name)] = l }
        return out
    }
}
