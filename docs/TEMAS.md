# Temas

Un tema es un archivo `.json`. No hay que recompilar nada, ni pedir permiso, ni
esperar una actualización: se escribe el archivo, se importa desde
**Ajustes → Apariencia → Temas**, y la app cambia de aspecto entera.

La app trae cuatro de ejemplo: `Medianoche`, `Vinilo`, `Neón` y `Papel`. Se
pueden compartir desde la misma galería (menú de cada tema → Compartir), y el
que se comparte es el JSON completo, así que sirve de base para hacer otro.

## Importar

1. Guarda el archivo en el teléfono, donde lo encuentres (Descargas sirve).
2. Ajustes → Apariencia → Temas → **Importar un tema (.json)**.
3. Elígelo. Se aplica al instante y queda copiado dentro de la app: si luego
   borras el archivo, el tema sigue puesto.

Para volver al aspecto de siempre: **Aspecto original**, arriba de la lista.

## Formato

```json
{
  "format": 1,
  "id": "mi-tema",
  "name": "Mi tema",
  "author": "Tu nombre",
  "description": "Cómo se ve, en una línea.",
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
```

| Campo | Obligatorio | Qué hace |
|---|---|---|
| `format` | sí | Versión del formato. Hoy es `1`. Un archivo con un número mayor se rechaza con un mensaje claro. |
| `id` | no | Identificador del tema. Minúsculas, números y guiones. Si falta, se saca del nombre. Importar dos veces el mismo `id` reemplaza el anterior. |
| `name` | sí | El nombre que se ve en la galería. |
| `author` | no | Quién lo hizo. Se muestra debajo del nombre. |
| `description` | no | Una línea sobre el aspecto. |
| `dark` | no | `true` (por defecto) o `false`. De qué esquema base parte. **Manda sobre el ajuste claro/oscuro**: si el tema es oscuro, la app se ve oscura aunque el sistema esté en claro, que es lo que se espera de un tema. |
| `colors` | sí | Al menos un color. Ver abajo. |
| `shapes` | no | Radio de las esquinas, en dp. |
| `typography` | no | Familia y tamaño de letra. |

Los campos que no existen se ignoran: un tema escrito para una versión futura
del formato carga igual en esta, con lo que esta entiende.

## Colores

Se aceptan `#RRGGBB` y `#AARRGGBB` (con transparencia), y `#RGB` abreviado.
**Los que falten se heredan del esquema base**, así que un tema con cuatro
colores ya se ve completo; los que estén, mandan.

Los nombres son los roles de Material 3. Los que más se notan:

| Rol | Dónde se ve |
|---|---|
| `primary` | Acento: botones, controles activos, el play. |
| `onPrimary` | Texto e iconos sobre `primary`. |
| `background` | El fondo de todas las pantallas. |
| `onBackground` | El texto sobre el fondo. |
| `surface` | Tarjetas, hojas, la barra de reproducción. |
| `onSurface` | Texto sobre las tarjetas. |
| `surfaceVariant` | Superficies de segundo nivel: campos, chips. |
| `onSurfaceVariant` | Texto secundario: subtítulos, metadatos. |
| `outline` | Bordes y separadores. |
| `outlineVariant` | Separadores suaves. |
| `secondary` / `tertiary` | Acentos alternos. |
| `error` / `onError` | Errores. |
| `surfaceContainer`, `surfaceContainerLow`, `surfaceContainerHigh`, `surfaceContainerHighest`, `surfaceContainerLowest` | Los cinco niveles de superficie que usa la interfaz; si no se tocan, salen del esquema base. |
| `surfaceBright` / `surfaceDim` | Extremos de brillo. |
| `inverseSurface` / `inverseOnSurface` / `inversePrimary` | Las piezas que van al revés (avisos flotantes). |
| `primaryContainer`, `secondaryContainer`, `tertiaryContainer` y sus `on…` | Rellenos de color con su texto. |

La lista completa que acepta la app está en `ThemeSpec.toColorScheme()`
(`app/src/main/java/com/music/bitchord/themes/ThemeSpec.kt`): cualquier rol que
Material 3 tenga en su `ColorScheme` se puede escribir ahí.

## Esquinas

```json
"shapes": { "small": 12, "medium": 18, "large": 26 }
```

- `small`: chips, miniaturas, pastillas pequeñas.
- `medium`: tarjetas y hojas.
- `large`: superficies grandes y botones principales.

En dp. `0` deja todo recto; `40` lo deja casi circular.

## Tipografía

```json
"typography": { "font": "sfpro", "scale": 1.0 }
```

- `font`: `sfpro` (la de siempre), `legacy` (la versión más pesada y apretada
  con la que la app salió), o vacío para respetar lo que el usuario eligió en
  Ajustes → Apariencia → Tipografía.
- `scale`: multiplicador del tamaño de letra. Se limita a `0.85`–`1.30` para
  que un tema no deje la app ilegible.

## Lo que un tema todavía no puede cambiar

Colores, esquinas y tipografía. Lo demás (formas de la barra, animaciones,
disposición de la pantalla de inicio, fondos con imagen) va a ir llegando como
campos nuevos del mismo formato; los temas viejos siguen funcionando porque los
campos nuevos son opcionales.

## Para quien toque el código

- Formato y validación: `themes/ThemeSpec.kt`.
- Dónde se guardan y cuál está puesto: `themes/ThemeStore.kt`. Los de la app
  viven en `assets/themes/`; los importados, en `filesDir/themes/`.
- Dónde se aplica: `ui/theme/Theme.kt`, en `BitChordTheme`.
- Galería: `ui/screens/ThemeGallery.kt`, que se abre desde Ajustes → Apariencia.
