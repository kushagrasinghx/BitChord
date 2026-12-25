package com.music.bitchord.themes

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Un tema es un archivo JSON, y [ThemeSpec] es la unica definicion de su
 * formato: si un campo no esta aqui, la app no lo conoce.
 *
 * La meta es que cualquiera pueda escribir un tema en un editor de texto y
 * verlo aplicado sin recompilar: se importa desde Ajustes > Apariencia > Temas
 * y la app lo pinta. Las claves desconocidas se ignoran a proposito, para que
 * un tema escrito para una version futura siga cargando en esta.
 */
@Serializable
data class ThemeSpec(
    /** Version del formato. Esta app entiende la 1. */
    val format: Int = 1,
    /** Identificador estable, minusculas y guiones. Si falta, se deriva de [name]. */
    val id: String = "",
    val name: String = "",
    val author: String = "",
    val description: String = "",
    /** Si el tema es claro u oscuro: de que esquema base parte. */
    val dark: Boolean = true,
    /**
     * Roles de color de Material 3 en hexadecimal (`#RRGGBB` o `#AARRGGBB`).
     * Los que falten se heredan del esquema base, asi que un tema con cuatro
     * colores ya se ve entero; los que esten mandan.
     */
    val colors: Map<String, String> = emptyMap(),
    val shapes: ThemeShapes = ThemeShapes(),
    val typography: ThemeTypography = ThemeTypography(),
) {
    val displayName: String get() = name.ifBlank { id }

    fun toColorScheme(): ColorScheme {
        var s = if (dark) darkColorScheme() else lightColorScheme()
        colors.forEach { (role, hex) ->
            val c = parseHexColor(hex) ?: return@forEach
            s = when (role.trim().lowercase()) {
                "primary" -> s.copy(primary = c)
                "onPrimary" -> s.copy(onPrimary = c)
                "primaryContainer" -> s.copy(primaryContainer = c)
                "onPrimaryContainer" -> s.copy(onPrimaryContainer = c)
                "inversePrimary" -> s.copy(inversePrimary = c)
                "secondary" -> s.copy(secondary = c)
                "onSecondary" -> s.copy(onSecondary = c)
                "secondaryContainer" -> s.copy(secondaryContainer = c)
                "onSecondaryContainer" -> s.copy(onSecondaryContainer = c)
                "tertiary" -> s.copy(tertiary = c)
                "onTertiary" -> s.copy(onTertiary = c)
                "tertiaryContainer" -> s.copy(tertiaryContainer = c)
                "onTertiaryContainer" -> s.copy(onTertiaryContainer = c)
                "background" -> s.copy(background = c)
                "onBackground" -> s.copy(onBackground = c)
                "surface" -> s.copy(surface = c)
                "onSurface" -> s.copy(onSurface = c)
                "surfaceVariant" -> s.copy(surfaceVariant = c)
                "onSurfaceVariant" -> s.copy(onSurfaceVariant = c)
                "surfaceTint" -> s.copy(surfaceTint = c)
                "inverseSurface" -> s.copy(inverseSurface = c)
                "inverseOnSurface" -> s.copy(inverseOnSurface = c)
                "error" -> s.copy(error = c)
                "onError" -> s.copy(onError = c)
                "errorContainer" -> s.copy(errorContainer = c)
                "onErrorContainer" -> s.copy(onErrorContainer = c)
                "outline" -> s.copy(outline = c)
                "outlineVariant" -> s.copy(outlineVariant = c)
                "scrim" -> s.copy(scrim = c)
                "surfaceBright" -> s.copy(surfaceBright = c)
                "surfaceDim" -> s.copy(surfaceDim = c)
                "surfaceContainer" -> s.copy(surfaceContainer = c)
                "surfaceContainerHigh" -> s.copy(surfaceContainerHigh = c)
                "surfaceContainerHighest" -> s.copy(surfaceContainerHighest = c)
                "surfaceContainerLow" -> s.copy(surfaceContainerLow = c)
                "surfaceContainerLowest" -> s.copy(surfaceContainerLowest = c)
                else -> s
            }
        }
        return s
    }
}

@Serializable
data class ThemeShapes(
    /** Esquinas pequenas: chips, miniaturas. En dp. */
    val small: Int = 12,
    /** Esquinas de tarjetas y hojas. */
    val medium: Int = 18,
    /** Esquinas de superficies grandes y botones principales. */
    val large: Int = 26,
)

@Serializable
data class ThemeTypography(
    /** `sfpro`, `legacy`, o vacio para respetar el ajuste del usuario. */
    val font: String = "",
    /** Multiplicador del tamano de letra, entre 0.85 y 1.30. */
    val scale: Float = 1f,
)

object ThemeFormat {
    const val VERSION = 1
    const val MAX_FILE_BYTES = 64 * 1024

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
        encodeDefaults = true
    }

    /** Un id valido: minusculas, numeros y guiones, de 2 a 40 caracteres. */
    fun sanitizeId(raw: String): String {
        val base = raw.trim().lowercase()
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .trim('-')
            .replace(Regex("-+"), "-")
        return base.take(40).ifBlank { "tema" }
    }

    /** Lee un tema de un texto JSON, o explica por que no se pudo. */
    fun parse(text: String): Result<ThemeSpec> {
        if (text.length > MAX_FILE_BYTES) {
            return Result.failure(ThemeException("El archivo es demasiado grande."))
        }
        val spec = try {
            json.decodeFromString(ThemeSpec.serializer(), text)
        } catch (e: Exception) {
            return Result.failure(ThemeException("No es un tema valido: ${e.message?.lineSequence()?.first() ?: "JSON roto"}"))
        }
        if (spec.format > VERSION) {
            return Result.failure(ThemeException("El tema usa el formato ${spec.format} y esta version entiende hasta el $VERSION."))
        }
        if (spec.name.isBlank() && spec.id.isBlank()) {
            return Result.failure(ThemeException("Al tema le falta el nombre."))
        }
        if (spec.colors.isEmpty()) {
            return Result.failure(ThemeException("El tema no trae ningun color."))
        }
        return Result.success(
            spec.copy(
                id = sanitizeId(spec.id.ifBlank { spec.name }),
                typography = spec.typography.copy(scale = spec.typography.scale.coerceIn(0.85f, 1.30f)),
            )
        )
    }

    fun encode(spec: ThemeSpec): String = json.encodeToString(ThemeSpec.serializer(), spec)
}

class ThemeException(message: String) : Exception(message)

/** `#RRGGBB` o `#AARRGGBB`; lo que no sea eso devuelve null en vez de romper. */
fun parseHexColor(raw: String): Color? {
    val s = raw.trim().removePrefix("#")
    return try {
        when (s.length) {
            3 -> Color(
                s[0].digitToInt(16) * 17,
                s[1].digitToInt(16) * 17,
                s[2].digitToInt(16) * 17,
            )
            6 -> Color(0xFF000000L.toInt() or s.toLong(16).toInt())
            8 -> Color(s.toLong(16).toInt())
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
