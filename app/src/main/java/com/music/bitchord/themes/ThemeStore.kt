package com.music.bitchord.themes

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** De donde salio un tema: los que trae la app, o uno que importo el usuario. */
enum class ThemeSource { BUILTIN, USER }

data class InstalledTheme(val spec: ThemeSpec, val source: ThemeSource) {
    val canDelete: Boolean get() = source == ThemeSource.USER
}

/**
 * Los temas instalados y el que esta puesto.
 *
 * Un tema no se compila: es un JSON. Los que trae la app viven en `assets/themes`
 * y los que importa el usuario se copian a `filesDir/themes`, que es privado de
 * la app y sobrevive a que el archivo original se borre o a que el telefono
 * reinicie. El activo se recuerda por id en SharedPreferences.
 *
 * Es un objeto global a proposito, como AppSettings: el tema se lee desde el
 * arbol de Compose entero y pasarlo por parametro obligaria a tocar cada
 * pantalla.
 */
object ThemeStore {
    private const val PREFS = "theme_store"
    private const val KEY_ACTIVE = "active_id"
    private const val DIR = "themes"
    private const val ASSET_DIR = "themes"

    private val _themes = MutableStateFlow<List<InstalledTheme>>(emptyList())

    /** Todos los temas instalados: primero los de la app, luego los importados. */
    val themes = _themes.asStateFlow()

    private val _active = MutableStateFlow<InstalledTheme?>(null)

    /** El tema puesto, o null para el aspecto de siempre. */
    val active = _active.asStateFlow()

    @Volatile
    private var initialized = false

    /** Lee los temas del disco. Idempotente: llamarlo en cada arranque es seguro. */
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
        }
        reload(context)
    }

    fun reload(context: Context) {
        val app = context.applicationContext
        val builtins = readBuiltins(app).map { InstalledTheme(it, ThemeSource.BUILTIN) }
        val user = readUser(app).map { InstalledTheme(it, ThemeSource.USER) }
        // Un tema importado con el mismo id que uno de la app gana: el usuario lo
        // puso a proposito.
        val byId = LinkedHashMap<String, InstalledTheme>()
        builtins.forEach { byId[it.spec.id] = it }
        user.forEach { byId[it.spec.id] = it }
        _themes.value = byId.values.sortedBy { it.spec.displayName.lowercase() }

        val activeId = prefs(app).getString(KEY_ACTIVE, null)
        _active.value = _themes.value.firstOrNull { it.spec.id == activeId }
    }

    /** Pone un tema. Devuelve false si no existe. */
    fun apply(context: Context, id: String): Boolean {
        val app = context.applicationContext
        val target = _themes.value.firstOrNull { it.spec.id == id } ?: return false
        prefs(app).edit().putString(KEY_ACTIVE, target.spec.id).apply()
        _active.value = target
        return true
    }

    /** Vuelve al aspecto de siempre. */
    fun clear(context: Context) {
        prefs(context.applicationContext).edit().remove(KEY_ACTIVE).apply()
        _active.value = null
    }

    /**
     * Importa un tema desde el archivo que eligio el usuario. Lo copia dentro de
     * la app antes de devolverlo, asi que el tema sigue ahi aunque el archivo se
     * mueva, se borre o viva en una tarjeta SD que ya no esta.
     */
    fun import(context: Context, uri: Uri): Result<InstalledTheme> {
        val app = context.applicationContext
        val text = try {
            app.contentResolver.openInputStream(uri)?.use { stream ->
                val bytes = stream.readBytes()
                if (bytes.size > ThemeFormat.MAX_FILE_BYTES) {
                    return Result.failure(ThemeException("El archivo es demasiado grande."))
                }
                bytes.toString(Charsets.UTF_8)
            } ?: return Result.failure(ThemeException("No se pudo abrir el archivo."))
        } catch (e: Exception) {
            return Result.failure(ThemeException("No se pudo leer el archivo: ${e.message ?: "error desconocido"}"))
        }
        val spec = ThemeFormat.parse(text).getOrElse { return Result.failure(it) }
        return try {
            val dir = userDir(app).apply { mkdirs() }
            File(dir, "${spec.id}.json").writeText(ThemeFormat.encode(spec))
            reload(app)
            val installed = _themes.value.firstOrNull { it.spec.id == spec.id }
                ?: InstalledTheme(spec, ThemeSource.USER)
            Result.success(installed)
        } catch (e: Exception) {
            Result.failure(ThemeException("No se pudo guardar el tema: ${e.message ?: "error desconocido"}"))
        }
    }

    /** Borra un tema importado. Los de la app no se borran: se puede volver a ellos. */
    fun delete(context: Context, id: String): Boolean {
        val app = context.applicationContext
        val target = _themes.value.firstOrNull { it.spec.id == id } ?: return false
        if (!target.canDelete) return false
        val file = File(userDir(app), "${target.spec.id}.json")
        val removed = file.exists() && file.delete()
        if (_active.value?.spec?.id == id) clear(app)
        reload(app)
        return removed
    }

    /** El JSON de un tema, para compartirlo o para copiarlo de base. */
    fun exportText(theme: InstalledTheme): String = ThemeFormat.encode(theme.spec)

    /**
     * Plantilla para escribir un tema desde cero: todos los campos del formato,
     * con valores de ejemplo que se pueden cambiar uno por uno.
     */
    fun template(): String = TEMPLATE

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun userDir(context: Context) = File(context.filesDir, DIR)

    private fun readBuiltins(context: Context): List<ThemeSpec> {
        val assets = context.assets
        val names = try {
            assets.list(ASSET_DIR)?.filter { it.endsWith(".json") } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        return names.sorted().mapNotNull { name ->
            try {
                assets.open("$ASSET_DIR/$name").use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (_: Exception) {
                null
            }?.let { ThemeFormat.parse(it).getOrNull() }
        }
    }

    private fun readUser(context: Context): List<ThemeSpec> {
        val files = userDir(context).listFiles()?.filter { it.isFile && it.name.endsWith(".json") } ?: return emptyList()
        return files.sortedBy { it.name }.mapNotNull { file ->
            try {
                if (file.length() > ThemeFormat.MAX_FILE_BYTES) return@mapNotNull null
                ThemeFormat.parse(file.readText()).getOrNull()
            } catch (_: Exception) {
                null
            }
        }
    }

    private val TEMPLATE = """
{
  "format": 1,
  "id": "mi-tema",
  "name": "Mi tema",
  "author": "Tu nombre",
  "description": "Como se ve, en una linea.",
  "dark": true,
  "colors": {
    "primary": "#B388FF",
    "onPrimary": "#16002E",
    "background": "#07060B",
    "onBackground": "#ECE8F5",
    "surface": "#0E0B16",
    "onSurface": "#ECE8F5",
    "surfaceVariant": "#1B1626",
    "onSurfaceVariant": "#A79FBB",
    "outline": "#3A3348"
  },
  "shapes": { "small": 12, "medium": 18, "large": 26 },
  "typography": { "font": "sfpro", "scale": 1.0 }
}
""".trimIndent()
}
