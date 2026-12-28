package com.greenbugx.ansimuz.ui.theme

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnsimuzTypographyTest {
    @Test
    fun primaryTypographyUsesInterAndHierarchyWeights() {
        val styles =
            listOf(
                AnsimuzTypography.displayLarge to FontWeight.Bold,
                AnsimuzTypography.displayMedium to FontWeight.Bold,
                AnsimuzTypography.displaySmall to FontWeight.Bold,
                AnsimuzTypography.headlineLarge to FontWeight.Bold,
                AnsimuzTypography.headlineMedium to FontWeight.Bold,
                AnsimuzTypography.headlineSmall to FontWeight.SemiBold,
                AnsimuzTypography.titleLarge to FontWeight.SemiBold,
                AnsimuzTypography.titleMedium to FontWeight.SemiBold,
                AnsimuzTypography.titleSmall to FontWeight.SemiBold,
                AnsimuzTypography.bodyLarge to FontWeight.Normal,
                AnsimuzTypography.bodyMedium to FontWeight.Normal,
                AnsimuzTypography.bodySmall to FontWeight.Normal,
                AnsimuzTypography.labelLarge to FontWeight.Medium,
                AnsimuzTypography.labelMedium to FontWeight.Medium,
                AnsimuzTypography.labelSmall to FontWeight.Medium,
            )

        styles.forEach { (style, expectedWeight) ->
            assertEquals(AnsimuzFonts.Inter, style.fontFamily)
            assertEquals(expectedWeight, style.fontWeight)
            assertTrue("fontSize must be sp", style.fontSize.isSp)
            assertTrue("lineHeight must be sp", style.lineHeight.isSp)
            assertTrue("lineHeight must exceed fontSize", style.lineHeight.value >= style.fontSize.value)
        }
    }

    @Test
    fun monospaceRolesUseGeistMonoAndWeights400To600() {
        val monoRoles =
            listOf(
                AnsimuzTextStyles.monoDiagnostic to FontWeight.Normal,
                AnsimuzTextStyles.monoCode to FontWeight.Normal,
                AnsimuzTextStyles.monoTimestamp to FontWeight.Medium,
                AnsimuzTextStyles.monoCodeEmphasis to FontWeight.Medium,
                AnsimuzTextStyles.monoCodeStrong to FontWeight.SemiBold,
            )

        monoRoles.forEach { (style, expectedWeight) ->
            assertEquals(AnsimuzFonts.GeistMono, style.fontFamily)
            assertEquals(expectedWeight, style.fontWeight)
            assertTrue("fontSize must be sp", style.fontSize.isSp)
            assertTrue("lineHeight must be sp", style.lineHeight.isSp)
        }
    }

    @Test
    fun extendedUiRolesAvoidExcessiveBoldnessOnSmallText() {
        assertEquals(AnsimuzFonts.GeistPixel, AnsimuzTextStyles.brandWordmark.fontFamily)
        assertEquals(FontWeight.Bold, AnsimuzTextStyles.brandWordmark.fontWeight)

        assertEquals(AnsimuzFonts.Inter, AnsimuzTextStyles.sectionHeader.fontFamily)
        assertEquals(FontWeight.ExtraBold, AnsimuzTextStyles.sectionHeader.fontWeight)

        assertEquals(AnsimuzFonts.Inter, AnsimuzTextStyles.playerHeroTitle.fontFamily)
        assertEquals(FontWeight.Bold, AnsimuzTextStyles.playerHeroTitle.fontWeight)

        assertEquals(FontWeight.SemiBold, AnsimuzTextStyles.cardOverlayTitle.fontWeight)
        assertEquals(FontWeight.SemiBold, AnsimuzTextStyles.panelHeaderTitle.fontWeight)
        assertEquals(FontWeight.SemiBold, AnsimuzTextStyles.chipSelected.fontWeight)
        assertEquals(FontWeight.Medium, AnsimuzTextStyles.chipUnselected.fontWeight)
        assertEquals(FontWeight.SemiBold, AnsimuzTextStyles.queueRowActive.fontWeight)
        assertEquals(FontWeight.Medium, AnsimuzTextStyles.queueRowInactive.fontWeight)

        val interList = AnsimuzFonts.Inter as? androidx.compose.ui.text.font.FontListFontFamily
        val monoList = AnsimuzFonts.GeistMono as? androidx.compose.ui.text.font.FontListFontFamily
        val pixelList = AnsimuzFonts.GeistPixel as? androidx.compose.ui.text.font.FontListFontFamily
        assertTrue(interList != null && interList.fonts.all { it is VariableResourceFont })
        assertTrue(monoList != null && monoList.fonts.all { it is VariableResourceFont })
        assertTrue(pixelList != null && pixelList.fonts.all { it is ResourceFont })
    }
}
