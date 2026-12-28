package com.greenbugx.ansimuz.ui.theme

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import androidx.annotation.FontRes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import com.greenbugx.ansimuz.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFontFamily
import android.graphics.fonts.FontStyle as PlatformFontStyle

private const val TYPE_LOG_TAG = "AnsimuzType"

private object VariableResourceTypefaceLoader : AndroidFont.TypefaceLoader {
    private val typefaceCache = ConcurrentHashMap<Long, Typeface>()
    private val loadLocks = Array(16) { Any() }
    private val prewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun loadBlocking(
        context: Context,
        font: AndroidFont,
    ): Typeface? {
        if (font !is VariableResourceFont) return null
        val key = cacheKey(font.resId, font.weight.weight)
        typefaceCache[key]?.let { return it }
        synchronized(loadLocks[(key and 0x0FL).toInt()]) {
            typefaceCache[key]?.let { return it }
            return buildVariableTypeface(context, font.resId, font.weight.weight)?.also { built ->
                typefaceCache[key] = built
            }
        }
    }

    override suspend fun awaitLoad(
        context: Context,
        font: AndroidFont,
    ): Typeface? = withContext(Dispatchers.IO) { loadBlocking(context, font) }

    fun prewarm(context: Context) {
        val appContext = context.applicationContext
        prewarmScope.launch {
            val entries =
                arrayOf(
                    R.font.inter_variable to 400,
                    R.font.inter_variable to 500,
                    R.font.inter_variable to 600,
                    R.font.inter_variable to 700,
                    R.font.inter_variable to 800,
                    R.font.geist_mono_variable to 400,
                    R.font.geist_mono_variable to 500,
                    R.font.geist_mono_variable to 600,
                )
            for ((resId, weight) in entries) {
                val key = cacheKey(resId, weight)
                if (typefaceCache.containsKey(key)) continue
                synchronized(loadLocks[(key and 0x0FL).toInt()]) {
                    if (!typefaceCache.containsKey(key)) {
                        buildVariableTypeface(appContext, resId, weight)?.let { built ->
                            typefaceCache[key] = built
                        }
                    }
                }
            }
            try {
                ResourcesCompat.getFont(appContext, R.font.geist_pixel_variable)
            } catch (_: Throwable) {
            }
        }
    }

    private fun cacheKey(
        resId: Int,
        weight: Int,
    ): Long = (resId.toLong() shl 32) or (weight.toLong() and 0xffffffffL)

    private fun buildVariableTypeface(
        context: Context,
        resId: Int,
        weight: Int,
    ): Typeface? {
        val variation = "'wght' $weight"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val platformFont =
                    PlatformFont
                        .Builder(context.resources, resId)
                        .setFontVariationSettings(variation)
                        .setWeight(weight)
                        .build()
                val family = PlatformFontFamily.Builder(platformFont).build()
                return Typeface
                    .CustomFallbackBuilder(family)
                    .setStyle(
                        PlatformFontStyle(
                            weight,
                            PlatformFontStyle.FONT_SLANT_UPRIGHT,
                        ),
                    ).build()
            } catch (error: Throwable) {
                Log.w(TYPE_LOG_TAG, "API 29+ variable font load failed for weight=$weight", error)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val cachedFont = ensureCachedFontFile(context, resId)
                Typeface
                    .Builder(cachedFont)
                    .setFontVariationSettings(variation)
                    .setWeight(weight)
                    .build()
                    ?.let { return it }
            } catch (error: Throwable) {
                Log.w(TYPE_LOG_TAG, "API 26-28 variable font load failed for weight=$weight", error)
            }
        }
        return ResourcesCompat.getFont(context, resId)
    }

    @SuppressLint("ResourceType") // Font resources are raw files opened through openRawResource.
    private fun ensureCachedFontFile(
        context: Context,
        @FontRes resId: Int,
    ): File {
        val dir = File(context.cacheDir, "ansimuz_fonts").apply { mkdirs() }
        val target = File(dir, "$resId.ttf")
        if (target.exists() && target.length() > 0L) return target
        val tmp = File(dir, "$resId.tmp")
        context.resources.openRawResource(resId).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return target
    }
}

@OptIn(ExperimentalTextApi::class)
internal class VariableResourceFont(
    @FontRes val resId: Int,
    override val weight: FontWeight,
    override val style: FontStyle = FontStyle.Normal,
) : AndroidFont(
        loadingStrategy = FontLoadingStrategy.Blocking,
        typefaceLoader = VariableResourceTypefaceLoader,
        variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
    ) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VariableResourceFont) return false
        return resId == other.resId && weight == other.weight && style == other.style
    }

    override fun hashCode(): Int {
        var result = resId
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        return result
    }
}

/**
 * Bundled native fonts for ANSImuz.
 *
 * Only [Inter] (`inter_variable.ttf`), [GeistMono] (`geist_mono_variable.ttf`),
 * and [GeistPixel] (`geist_pixel_variable.ttf`, used exclusively for the
 * `ANSImuz` brand wordmark) are referenced at runtime so R8 / resource shrinking
 * omits unused font binaries (`roboto_variable.ttf`, `roboto_flex_variable.ttf`,
 * and unused Geist variants remain on disk without bloating the release APK or
 * Typeface cache). Variable `wght` instances are built via native
 * [Typeface.Builder] on API 26+ (falling back to [ResourcesCompat.getFont] on
 * API 24-25) so every weight renders its exact OpenType `wght` coordinate.
 */
object AnsimuzFonts {
    internal fun prewarm(context: Context) {
        VariableResourceTypefaceLoader.prewarm(context)
    }

    private fun variableFont(
        @FontRes resId: Int,
        weight: FontWeight,
    ): Font = VariableResourceFont(resId = resId, weight = weight)

    val Inter: FontFamily =
        FontFamily(
            variableFont(R.font.inter_variable, FontWeight.Normal),
            variableFont(R.font.inter_variable, FontWeight.Medium),
            variableFont(R.font.inter_variable, FontWeight.SemiBold),
            variableFont(R.font.inter_variable, FontWeight.Bold),
            variableFont(R.font.inter_variable, FontWeight.ExtraBold),
        )

    val GeistMono: FontFamily =
        FontFamily(
            variableFont(R.font.geist_mono_variable, FontWeight.Normal),
            variableFont(R.font.geist_mono_variable, FontWeight.Medium),
            variableFont(R.font.geist_mono_variable, FontWeight.SemiBold),
        )

    val GeistPixel: FontFamily =
        FontFamily(
            Font(
                resId = R.font.geist_pixel_variable,
                weight = FontWeight.Normal,
                style = FontStyle.Normal,
            ),
        )
}

/**
 * Material 3 typography scale using [AnsimuzFonts.Inter] and a four-step
 * variable weight hierarchy:
 * - 400 ([FontWeight.Normal]): body text, descriptions, metadata
 * - 500 ([FontWeight.Medium]): navigation items, buttons, chips, secondary labels
 * - 600 ([FontWeight.SemiBold]): section sub-headings, card/track titles, important labels
 * - 700 ([FontWeight.Bold]): prominent screen titles and hero headings
 */
val AnsimuzTypography =
    Typography(
        displayLarge =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Bold,
                fontSize = 36.sp,
                lineHeight = 44.sp,
                letterSpacing = (-0.8).sp,
            ),
        displayMedium =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Bold,
                fontSize = 30.sp,
                lineHeight = 36.sp,
                letterSpacing = (-0.6).sp,
            ),
        displaySmall =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                lineHeight = 32.sp,
                letterSpacing = (-0.4).sp,
            ),
        headlineLarge =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                lineHeight = 32.sp,
                letterSpacing = (-0.6).sp,
            ),
        headlineMedium =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp,
                lineHeight = 27.sp,
                letterSpacing = (-0.35).sp,
            ),
        headlineSmall =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                lineHeight = 24.sp,
                letterSpacing = (-0.2).sp,
            ),
        titleLarge =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 19.sp,
                lineHeight = 25.sp,
                letterSpacing = (-0.2).sp,
            ),
        titleMedium =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                letterSpacing = (-0.1).sp,
            ),
        titleSmall =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                letterSpacing = 0.sp,
            ),
        bodyLarge =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                letterSpacing = 0.sp,
            ),
        bodyMedium =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                letterSpacing = 0.sp,
            ),
        bodySmall =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.1.sp,
            ),
        labelLarge =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                letterSpacing = 0.sp,
            ),
        labelMedium =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                letterSpacing = 0.15.sp,
            ),
        labelSmall =
            TextStyle(
                fontFamily = AnsimuzFonts.Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                letterSpacing = 0.2.sp,
            ),
    )

/**
 * Semantic text roles beyond Material 3 slots, including [AnsimuzFonts.GeistMono]
 * monospaced styles for code, terminal output, timestamps, and technical readouts.
 */
@Immutable
data class AnsimuzExtendedTypography(
    val brandWordmark: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.GeistPixel,
            fontWeight = FontWeight.Bold,
            fontSize = 21.sp,
            lineHeight = 26.sp,
            letterSpacing = 0.sp,
        ),
    val sectionHeader: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            letterSpacing = (-0.45).sp,
        ),
    val playerHeroTitle: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.25).sp,
        ),
    val cardOverlayTitle: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            letterSpacing = (-0.15).sp,
        ),
    val panelHeaderTitle: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 21.sp,
            letterSpacing = (-0.15).sp,
        ),
    val chipSelected: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.sp,
        ),
    val chipUnselected: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.Medium,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.sp,
        ),
    val queueRowActive: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.sp,
        ),
    val queueRowInactive: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.Inter,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.sp,
        ),
    val monoTimestamp: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.GeistMono,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.sp,
        ),
    val monoDiagnostic: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.GeistMono,
            fontWeight = FontWeight.Normal,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            letterSpacing = 0.sp,
        ),
    val monoCode: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.GeistMono,
            fontWeight = FontWeight.Normal,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            letterSpacing = 0.sp,
        ),
    val monoCodeEmphasis: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.GeistMono,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            letterSpacing = 0.sp,
        ),
    val monoCodeStrong: TextStyle =
        TextStyle(
            fontFamily = AnsimuzFonts.GeistMono,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            letterSpacing = 0.sp,
        ),
)

val AnsimuzTextStyles = AnsimuzExtendedTypography()

val LocalAnsimuzTypography = staticCompositionLocalOf { AnsimuzTextStyles }
