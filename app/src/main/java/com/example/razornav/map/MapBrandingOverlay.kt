@file:Suppress("SpellCheckingInspection")

package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.graphics.withClip
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.VectorSource

class MapBrandingOverlay {

    private data class BrandSpec(
        val iconId: String,
        val symbol: String,
        val bgHex: String,
        val fgHex: String,
        val keywords: List<String>
    )

    private val brandSpecs = listOf(
        // Fuel & travel plazas
        BrandSpec(BRAND_SHEETZ, "S", "#DC2626", "#FFFFFF", listOf("sheetz")),
        BrandSpec(BRAND_WAWA, "W", "#7C2D12", "#FDE047", listOf("wawa")),
        BrandSpec(BRAND_ROYAL_FARMS, "RF", "#B91C1C", "#FACC15", listOf("royal farms")),
        BrandSpec(BRAND_RUTTER_S, "R", "#B91C1C", "#FFFFFF", listOf("rutter")),
        BrandSpec(BRAND_LOVES, "♥", "#DC2626", "#FACC15", listOf("love's", "loves travel")),
        BrandSpec(BRAND_PILOT, "P", "#DC2626", "#1D4ED8", listOf("pilot travel", "pilot flying j")),
        BrandSpec(BRAND_FLYING_J, "FJ", "#1D4ED8", "#FACC15", listOf("flying j")),
        BrandSpec(BRAND_CIRCLE_K, "K", "#DC2626", "#F97316", listOf("circle k")),
        BrandSpec(BRAND_SPEEDWAY, "SW", "#DC2626", "#FFFFFF", listOf("speedway")),
        BrandSpec(BRAND_GETGO, "GG", "#0F766E", "#FFFFFF", listOf("getgo")),
        BrandSpec(BRAND_BP, "BP", "#15803D", "#FACC15", listOf(" bp ", "bp gas", "bp station")),
        BrandSpec(BRAND_SHELL, "S", "#FACC15", "#DC2626", listOf("shell")),
        BrandSpec(BRAND_EXXON, "X", "#1D4ED8", "#DC2626", listOf("exxon")),
        BrandSpec(BRAND_MOBIL, "M", "#1D4ED8", "#DC2626", listOf("mobil")),
        BrandSpec(BRAND_MARATHON, "M", "#1E3A8A", "#38BDF8", listOf("marathon")),
        BrandSpec(BRAND_SUNOCO, "SU", "#1D4ED8", "#FACC15", listOf("sunoco")),
        BrandSpec(BRAND_VALERO, "V", "#0284C7", "#FFFFFF", listOf("valero")),
        BrandSpec(BRAND_CHEVRON, "C", "#1D4ED8", "#DC2626", listOf("chevron")),

        // Coffee, donuts & bakery
        BrandSpec(BRAND_STARBUCKS, "★", "#15803D", "#FFFFFF", listOf("starbucks")),
        BrandSpec(BRAND_DUNKIN, "DD", "#EA580C", "#DB2777", listOf("dunkin")),
        BrandSpec(BRAND_PANERA, "PB", "#3F6212", "#FEF08A", listOf("panera")),
        BrandSpec(BRAND_TIM_HORTONS, "TH", "#B91C1C", "#FFFFFF", listOf("tim hortons")),
        BrandSpec(BRAND_KRISPY_KREME, "KK", "#15803D", "#DC2626", listOf("krispy kreme")),

        // Burgers, chicken, tacos & fast food
        BrandSpec(BRAND_MCDONALDS, "M", "#DC2626", "#FACC15", listOf("mcdonald")),
        BrandSpec(BRAND_BURGER_KING, "BK", "#9A3412", "#FDE047", listOf("burger king")),
        BrandSpec(BRAND_WENDYS, "W", "#B91C1C", "#FFFFFF", listOf("wendy's", "wendys")),
        BrandSpec(BRAND_TACO_BELL, "TB", "#6D28D9", "#F5D0FE", listOf("taco bell")),
        BrandSpec(BRAND_KFC, "KFC", "#B91C1C", "#FFFFFF", listOf("kfc", "kentucky fried chicken")),
        BrandSpec(BRAND_CHICK_FIL_A, "CFA", "#B91C1C", "#FFFFFF", listOf("chick-fil-a", "chick fil a")),
        BrandSpec(BRAND_POPEYES, "P", "#EA580C", "#FACC15", listOf("popeyes")),
        BrandSpec(BRAND_ARBY_S, "A", "#991B1B", "#FACC15", listOf("arby's", "arbys")),
        BrandSpec(BRAND_SONIC, "S", "#1D4ED8", "#DC2626", listOf("sonic drive-in", "sonic")),
        BrandSpec(BRAND_FIVE_GUYS, "5G", "#B91C1C", "#FFFFFF", listOf("five guys")),
        BrandSpec(BRAND_CULVERS, "C", "#1D4ED8", "#FFFFFF", listOf("culver's", "culvers")),
        BrandSpec(BRAND_RAISING_CANES, "RC", "#DC2626", "#FACC15", listOf("raising cane's", "raising canes")),
        BrandSpec(BRAND_ZAXBYS, "Z", "#B91C1C", "#FACC15", listOf("zaxby's", "zaxbys")),
        BrandSpec(BRAND_WINGSTOP, "W", "#15803D", "#FFFFFF", listOf("wingstop")),
        BrandSpec(BRAND_BUFFALO_WILD_WINGS, "BWW", "#FACC15", "#0F172A", listOf("buffalo wild wings")),

        // Subs, pizza & casual dining
        BrandSpec(BRAND_SUBWAY, "S", "#15803D", "#FACC15", listOf("subway")),
        BrandSpec(BRAND_JERSEY_MIKES, "JM", "#1D4ED8", "#DC2626", listOf("jersey mike's", "jersey mikes")),
        BrandSpec(BRAND_FIREHOUSE_SUBS, "FH", "#DC2626", "#FFFFFF", listOf("firehouse subs")),
        BrandSpec(BRAND_CHIPOTLE, "C", "#7C2D12", "#FFFFFF", listOf("chipotle")),
        BrandSpec(BRAND_DOMINOS, "D", "#1D4ED8", "#DC2626", listOf("domino's", "dominos")),
        BrandSpec(BRAND_PIZZA_HUT, "PH", "#B91C1C", "#FACC15", listOf("pizza hut")),
        BrandSpec(BRAND_LITTLE_CAESARS, "LC", "#EA580C", "#FFFFFF", listOf("little caesars")),
        BrandSpec(BRAND_PAPA_JOHNS, "PJ", "#15803D", "#FFFFFF", listOf("papa john's", "papa johns")),
        BrandSpec(BRAND_APPLEBEES, "AB", "#B91C1C", "#FFFFFF", listOf("applebee's", "applebees")),
        BrandSpec(BRAND_CHILIS, "C", "#DC2626", "#FACC15", listOf("chili's", "chilis")),
        BrandSpec(BRAND_TEXAS_ROADHOUSE, "TR", "#7C2D12", "#FACC15", listOf("texas roadhouse")),
        BrandSpec(BRAND_OLIVE_GARDEN, "OG", "#3F6212", "#FEF08A", listOf("olive garden")),
        BrandSpec(BRAND_IHOP, "IHOP", "#1D4ED8", "#DC2626", listOf("ihop")),
        BrandSpec(BRAND_DENNYS, "D", "#1D4ED8", "#FACC15", listOf("denny's", "dennys")),
        BrandSpec(BRAND_WAFFLE_HOUSE, "WH", "#FACC15", "#0F172A", listOf("waffle house")),
        BrandSpec(BRAND_BRODERS, "B", "#1E3A8A", "#FFFFFF", listOf("broder")),

        // Grocery & supermarkets
        BrandSpec(BRAND_WEIS, "W", "#B91C1C", "#FFFFFF", listOf("weis markets", "weis")),
        BrandSpec(BRAND_GIANT, "G", "#DC2626", "#FFFFFF", listOf("giant food", "the giant company", "giant")),
        BrandSpec(BRAND_ALDI, "A", "#1D4ED8", "#F97316", listOf("aldi")),
        BrandSpec(BRAND_LIDL, "L", "#1D4ED8", "#FACC15", listOf("lidl")),
        BrandSpec(BRAND_TRADER_JOES, "TJ", "#B91C1C", "#FFFFFF", listOf("trader joe's", "trader joes")),
        BrandSpec(BRAND_WHOLE_FOODS, "WF", "#15803D", "#FFFFFF", listOf("whole foods")),
        BrandSpec(BRAND_COSTCO, "C", "#DC2626", "#1D4ED8", listOf("costco")),
        BrandSpec(BRAND_SAMS_CLUB, "SC", "#15803D", "#FACC15", listOf("sam's club", "sams club")),
        BrandSpec(BRAND_KROGER, "K", "#1D4ED8", "#FFFFFF", listOf("kroger")),
        BrandSpec(BRAND_PUBLIX, "P", "#15803D", "#FFFFFF", listOf("publix")),
        BrandSpec(BRAND_WEGMANS, "W", "#B91C1C", "#FFFFFF", listOf("wegmans")),

        // Big-box retail, home improvement & pharmacies
        BrandSpec(BRAND_TARGET, "◎", "#B91C1C", "#FFFFFF", listOf("target")),
        BrandSpec(BRAND_WALMART, "✸", "#1D4ED8", "#FACC15", listOf("walmart")),
        BrandSpec(BRAND_HOME_DEPOT, "HD", "#EA580C", "#FFFFFF", listOf("the home depot", "home depot")),
        BrandSpec(BRAND_LOWES, "L", "#1D4ED8", "#FFFFFF", listOf("lowe's", "lowes")),
        BrandSpec(BRAND_BEST_BUY, "BB", "#1D4ED8", "#FACC15", listOf("best buy")),
        BrandSpec(BRAND_CVS, "CVS", "#CC0000", "#FFFFFF", listOf("cvs")),
        BrandSpec(BRAND_WALGREENS, "W", "#DC2626", "#1D4ED8", listOf("walgreens")),
        BrandSpec(BRAND_RITE_AID, "RA", "#15803D", "#0284C7", listOf("rite aid"))
    )

    fun installOrUpdate(style: Style, isDarkOrDusk: Boolean) {
        val sourceId = resolveVectorSourceId(style) ?: return
        installHighwayShields(style, sourceId, isDarkOrDusk)
        installBrandPois(style, sourceId, isDarkOrDusk)
    }

    private fun resolveVectorSourceId(style: Style): String? {
        style.getSource(OPENMAPTILES_SOURCE_ID)?.let { return it.id }
        return style.sources.firstOrNull { it is VectorSource }?.id
    }

    private fun findFirstBaseLabelLayerId(style: Style): String? {
        for (layer in style.layers) {
            if (layer is SymbolLayer && !isOverlaySymbolLayer(layer.id)) {
                return layer.id
            }
        }
        return null
    }

    private fun installHighwayShields(style: Style, sourceId: String, isDarkOrDusk: Boolean) {
        if (style.getLayerAs<SymbolLayer>(HIGHWAY_SHIELDS_LAYER_ID) != null) return

        style.removeImage(SHIELD_INTERSTATE_ICON_ID)
        style.removeImage(SHIELD_US_ICON_ID)
        style.removeImage(SHIELD_PA_ICON_ID)

        style.addImage(SHIELD_INTERSTATE_ICON_ID, createInterstateShieldBitmap())
        style.addImage(SHIELD_US_ICON_ID, createUsRouteShieldBitmap())
        style.addImage(SHIELD_PA_ICON_ID, createPaKeystoneShieldBitmap())

        val shieldTextColor = if (isDarkOrDusk) "#F8FAFC".toColorInt() else "#0F172A".toColorInt()
        val shieldHaloColor = if (isDarkOrDusk) "#090D16".toColorInt() else Color.WHITE

        val rawNetwork = Expression.downcase(
            Expression.toString(
                Expression.coalesce(
                    Expression.get("network"),
                    Expression.get("ref_network"),
                    Expression.literal("")
                )
            )
        )
        val rawRef = Expression.toString(
            Expression.coalesce(
                Expression.get("ref"),
                Expression.literal("")
            )
        )

        val shieldImageExpr = Expression.switchCase(
            Expression.any(
                Expression.eq(rawNetwork, Expression.literal("us:i")),
                Expression.eq(rawNetwork, Expression.literal("i")),
                Expression.eq(rawNetwork, Expression.literal("interstate")),
                Expression.gte(Expression.indexOf(rawNetwork, Expression.literal("us:i")), Expression.literal(0))
            ),
            Expression.literal(SHIELD_INTERSTATE_ICON_ID),
            Expression.any(
                Expression.eq(rawNetwork, Expression.literal("us:us")),
                Expression.eq(rawNetwork, Expression.literal("us")),
                Expression.gte(Expression.indexOf(rawNetwork, Expression.literal("us:us")), Expression.literal(0))
            ),
            Expression.literal(SHIELD_US_ICON_ID),
            Expression.any(
                Expression.eq(rawNetwork, Expression.literal("us:pa")),
                Expression.eq(rawNetwork, Expression.literal("pa")),
                Expression.gte(Expression.indexOf(rawNetwork, Expression.literal("us:pa")), Expression.literal(0))
            ),
            Expression.literal(SHIELD_PA_ICON_ID),
            Expression.literal("")
        )

        val shieldLayer = SymbolLayer(HIGHWAY_SHIELDS_LAYER_ID, sourceId)
        shieldLayer.sourceLayer = "transportation_name"
        shieldLayer.minZoom = 8.5f
        shieldLayer.setFilter(
            Expression.all(
                Expression.neq(rawRef, Expression.literal("")),
                Expression.neq(shieldImageExpr, Expression.literal(""))
            )
        )
        shieldLayer.setProperties(
            PropertyFactory.iconImage(shieldImageExpr),
            PropertyFactory.iconSize(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(8.5f, 0.72f),
                    Expression.stop(12.0f, 0.90f),
                    Expression.stop(15.0f, 1.05f)
                )
            ),
            PropertyFactory.iconAllowOverlap(false),
            PropertyFactory.iconIgnorePlacement(false),
            PropertyFactory.iconPadding(8f),
            PropertyFactory.textField(rawRef),
            PropertyFactory.textSize(10.5f),
            PropertyFactory.textColor(shieldTextColor),
            PropertyFactory.textHaloColor(shieldHaloColor),
            PropertyFactory.textHaloWidth(1.2f),
            PropertyFactory.textAllowOverlap(false),
            PropertyFactory.textIgnorePlacement(false)
        )

        val beforeLabel = findFirstBaseLabelLayerId(style)
        if (beforeLabel != null) {
            style.addLayerBelow(shieldLayer, beforeLabel)
        } else {
            style.addLayer(shieldLayer)
        }
    }

    private fun installBrandPois(style: Style, sourceId: String, isDarkOrDusk: Boolean) {
        if (style.getLayerAs<SymbolLayer>(BRAND_ICONS_LAYER_ID) != null) return

        for (spec in brandSpecs) {
            style.removeImage(spec.iconId)
            style.addImage(spec.iconId, createBrandBadgeBitmap(spec.symbol, spec.bgHex, spec.fgHex))
        }

        val lowerName = Expression.downcase(
            Expression.toString(
                Expression.coalesce(
                    Expression.get("name"),
                    Expression.literal("")
                )
            )
        )

        fun matchesAnyKeyword(keywords: List<String>): Expression {
            val checks: List<Expression> = keywords.map { kw ->
                Expression.gte(Expression.indexOf(lowerName, Expression.literal(kw)), Expression.literal(0))
            }
            return Expression.any(*checks.toTypedArray())
        }

        val switchArgs = mutableListOf<Expression>()
        for (spec in brandSpecs) {
            switchArgs.add(matchesAnyKeyword(spec.keywords))
            switchArgs.add(Expression.literal(spec.iconId))
        }
        switchArgs.add(Expression.literal(""))

        val badgeImageExpr = Expression.switchCase(*switchArgs.toTypedArray())
        val opacity = if (isDarkOrDusk) 0.88f else 0.98f

        val brandLayer = SymbolLayer(BRAND_ICONS_LAYER_ID, sourceId)
        brandLayer.sourceLayer = "poi"
        brandLayer.minZoom = 14.0f
        brandLayer.setFilter(Expression.neq(badgeImageExpr, Expression.literal("")))
        brandLayer.setProperties(
            PropertyFactory.iconImage(badgeImageExpr),
            PropertyFactory.iconSize(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(14.0f, 0.80f),
                    Expression.stop(16.0f, 0.94f)
                )
            ),
            PropertyFactory.iconOpacity(opacity),
            PropertyFactory.iconAllowOverlap(false),
            PropertyFactory.iconIgnorePlacement(false),
            PropertyFactory.iconPadding(8f)
        )

        val beforeLabel = findFirstBaseLabelLayerId(style)
        if (beforeLabel != null) {
            style.addLayerBelow(brandLayer, beforeLabel)
        } else {
            style.addLayer(brandLayer)
        }
    }

    private fun createInterstateShieldBitmap(): Bitmap {
        val width = 92
        val height = 76
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)

        val rect = RectF(6f, 6f, width - 6f, height - 6f)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#1D4ED8".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, 14f, 14f, bodyPaint)

        val headerRect = RectF(6f, 6f, width - 6f, 26f)
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#DC2626".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.withClip(headerRect) {
            drawRoundRect(rect, 14f, 14f, headerPaint)
        }

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(rect, 14f, 14f, borderPaint)
        return bitmap
    }

    private fun createUsRouteShieldBitmap(): Bitmap {
        val width = 88
        val height = 76
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#0F172A".toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            strokeJoin = Paint.Join.ROUND
        }

        val path = Path().apply {
            moveTo(10f, 12f)
            lineTo(width - 10f, 12f)
            quadTo(width - 6f, height * 0.65f, width * 0.5f, height - 6f)
            quadTo(6f, height * 0.65f, 10f, 12f)
            close()
        }
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
        return bitmap
    }

    private fun createPaKeystoneShieldBitmap(): Bitmap {
        val width = 92
        val height = 76
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#0F172A".toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            strokeJoin = Paint.Join.ROUND
        }

        val path = Path().apply {
            moveTo(12f, 10f)
            lineTo(width - 12f, 10f)
            quadTo(width * 0.78f, height * 0.48f, width - 8f, height - 8f)
            lineTo(8f, height - 8f)
            quadTo(width * 0.22f, height * 0.48f, 12f, 10f)
            close()
        }
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
        return bitmap
    }

    private fun createBrandBadgeBitmap(
        symbol: String,
        bgColorHex: String,
        fgColorHex: String
    ): Bitmap {
        val size = 68
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColorHex.toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.42f, bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        canvas.drawCircle(cx, cy, size * 0.42f, ringPaint)

        val fontSize = when {
            symbol.length >= 3 -> 16f
            symbol.length == 2 -> 20f
            else -> 27f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fgColorHex.toColorInt()
            textSize = fontSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baselineY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(symbol, cx, baselineY, textPaint)
        return bitmap
    }

    companion object {
        const val HIGHWAY_SHIELDS_LAYER_ID = "razornav-highway-shields-layer"
        const val BRAND_ICONS_LAYER_ID = "razornav-brand-icons-layer"

        private const val OPENMAPTILES_SOURCE_ID = "openmaptiles"
        private const val SHIELD_INTERSTATE_ICON_ID = "razornav-shield-interstate"
        private const val SHIELD_US_ICON_ID = "razornav-shield-us"
        private const val SHIELD_PA_ICON_ID = "razornav-shield-pa"

        private const val BRAND_SHEETZ = "razornav-brand-sheetz"
        private const val BRAND_WAWA = "razornav-brand-wawa"
        private const val BRAND_ROYAL_FARMS = "razornav-brand-royal-farms"
        private const val BRAND_RUTTER_S = "razornav-brand-rutters"
        private const val BRAND_LOVES = "razornav-brand-loves"
        private const val BRAND_PILOT = "razornav-brand-pilot"
        private const val BRAND_FLYING_J = "razornav-brand-flying-j"
        private const val BRAND_CIRCLE_K = "razornav-brand-circle-k"
        private const val BRAND_SPEEDWAY = "razornav-brand-speedway"
        private const val BRAND_GETGO = "razornav-brand-getgo"
        private const val BRAND_BP = "razornav-brand-bp"
        private const val BRAND_SHELL = "razornav-brand-shell"
        private const val BRAND_EXXON = "razornav-brand-exxon"
        private const val BRAND_MOBIL = "razornav-brand-mobil"
        private const val BRAND_MARATHON = "razornav-brand-marathon"
        private const val BRAND_SUNOCO = "razornav-brand-sunoco"
        private const val BRAND_VALERO = "razornav-brand-valero"
        private const val BRAND_CHEVRON = "razornav-brand-chevron"

        private const val BRAND_STARBUCKS = "razornav-brand-starbucks"
        private const val BRAND_DUNKIN = "razornav-brand-dunkin"
        private const val BRAND_PANERA = "razornav-brand-panera"
        private const val BRAND_TIM_HORTONS = "razornav-brand-tim-hortons"
        private const val BRAND_KRISPY_KREME = "razornav-brand-krispy-kreme"

        private const val BRAND_MCDONALDS = "razornav-brand-mcdonalds"
        private const val BRAND_BURGER_KING = "razornav-brand-burger-king"
        private const val BRAND_WENDYS = "razornav-brand-wendys"
        private const val BRAND_TACO_BELL = "razornav-brand-taco-bell"
        private const val BRAND_KFC = "razornav-brand-kfc"
        private const val BRAND_CHICK_FIL_A = "razornav-brand-chick-fil-a"
        private const val BRAND_POPEYES = "razornav-brand-popeyes"
        private const val BRAND_ARBY_S = "razornav-brand-arbys"
        private const val BRAND_SONIC = "razornav-brand-sonic"
        private const val BRAND_FIVE_GUYS = "razornav-brand-five-guys"
        private const val BRAND_CULVERS = "razornav-brand-culvers"
        private const val BRAND_RAISING_CANES = "razornav-brand-raising-canes"
        private const val BRAND_ZAXBYS = "razornav-brand-zaxbys"
        private const val BRAND_WINGSTOP = "razornav-brand-wingstop"
        private const val BRAND_BUFFALO_WILD_WINGS = "razornav-brand-bww"

        private const val BRAND_SUBWAY = "razornav-brand-subway"
        private const val BRAND_JERSEY_MIKES = "razornav-brand-jersey-mikes"
        private const val BRAND_FIREHOUSE_SUBS = "razornav-brand-firehouse-subs"
        private const val BRAND_CHIPOTLE = "razornav-brand-chipotle"
        private const val BRAND_DOMINOS = "razornav-brand-dominos"
        private const val BRAND_PIZZA_HUT = "razornav-brand-pizza-hut"
        private const val BRAND_LITTLE_CAESARS = "razornav-brand-little-caesars"
        private const val BRAND_PAPA_JOHNS = "razornav-brand-papa-johns"
        private const val BRAND_APPLEBEES = "razornav-brand-applebees"
        private const val BRAND_CHILIS = "razornav-brand-chilis"
        private const val BRAND_TEXAS_ROADHOUSE = "razornav-brand-texas-roadhouse"
        private const val BRAND_OLIVE_GARDEN = "razornav-brand-olive-garden"
        private const val BRAND_IHOP = "razornav-brand-ihop"
        private const val BRAND_DENNYS = "razornav-brand-dennys"
        private const val BRAND_WAFFLE_HOUSE = "razornav-brand-waffle-house"
        private const val BRAND_BRODERS = "razornav-brand-broders"

        private const val BRAND_WEIS = "razornav-brand-weis"
        private const val BRAND_GIANT = "razornav-brand-giant"
        private const val BRAND_ALDI = "razornav-brand-aldi"
        private const val BRAND_LIDL = "razornav-brand-lidl"
        private const val BRAND_TRADER_JOES = "razornav-brand-trader-joes"
        private const val BRAND_WHOLE_FOODS = "razornav-brand-whole-foods"
        private const val BRAND_COSTCO = "razornav-brand-costco"
        private const val BRAND_SAMS_CLUB = "razornav-brand-sams-club"
        private const val BRAND_KROGER = "razornav-brand-kroger"
        private const val BRAND_PUBLIX = "razornav-brand-publix"
        private const val BRAND_WEGMANS = "razornav-brand-wegmans"

        private const val BRAND_TARGET = "razornav-brand-target"
        private const val BRAND_WALMART = "razornav-brand-walmart"
        private const val BRAND_HOME_DEPOT = "razornav-brand-home-depot"
        private const val BRAND_LOWES = "razornav-brand-lowes"
        private const val BRAND_BEST_BUY = "razornav-brand-best-buy"
        private const val BRAND_CVS = "razornav-brand-cvs"
        private const val BRAND_WALGREENS = "razornav-brand-walgreens"
        private const val BRAND_RITE_AID = "razornav-brand-rite-aid"

        fun isOverlaySymbolLayer(layerId: String): Boolean =
            layerId == HIGHWAY_SHIELDS_LAYER_ID || layerId == BRAND_ICONS_LAYER_ID
    }
}