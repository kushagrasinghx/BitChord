/**
 * The listener's custom font, loaded from Google Fonts and applied over the
 * app's type tokens (`--font-family`/`--font-display`/`--font-mono` in
 * tokens.css). '' (or nothing stored) keeps the bundled Poppins. The custom
 * family always falls back to Poppins, so offline the app still renders in
 * Poppins until (unless) the Google stylesheet arrives.
 */

const FONT_KEY = 'bitchord:font-family';
const LINK_ID = 'bitchord-custom-font';

export interface FontPreset {
  value: string;
  label: string;
}

export const FONT_PRESETS: FontPreset[] = [
  { value: '', label: 'Poppins (Default)' },
  { value: 'Inter', label: 'Inter' },
  { value: 'Outfit', label: 'Outfit' },
  { value: 'DM Sans', label: 'DM Sans' },
  { value: 'Roboto', label: 'Roboto' },
  { value: 'Lato', label: 'Lato' },
  { value: 'Montserrat', label: 'Montserrat' },
  { value: 'Oswald', label: 'Oswald' },
  { value: 'Raleway', label: 'Raleway' },
  { value: 'Space Grotesk', label: 'Space Grotesk' },
  { value: 'Playfair Display', label: 'Playfair Display' },
  { value: 'Merriweather', label: 'Merriweather' },
];

/** A Google Fonts family name: letters, digits and spaces, sane length. */
export function normalizeFontName(raw: string): string | null {
  const name = raw.trim().replace(/\s+/g, ' ');
  if (!name) return null;
  return /^[A-Za-z][A-Za-z0-9 ]{0,48}$/.test(name) ? name : null;
}

export function getStoredCustomFont(): string {
  try {
    return normalizeFontName(localStorage.getItem(FONT_KEY) ?? '') ?? '';
  } catch {
    return '';
  }
}

export function setStoredCustomFont(name: string): void {
  try {
    if (name) localStorage.setItem(FONT_KEY, name);
    else localStorage.removeItem(FONT_KEY);
  } catch {}
}

function googleFontsUrl(name: string): string {
  const family = encodeURIComponent(name.replace(/ /g, '+'));
  return `https://fonts.googleapis.com/css2?family=${family}:wght@400;500;600;700&display=swap`;
}

function clearFontVars(): void {
  const root = document.documentElement;
  root.style.removeProperty('--font-family');
  root.style.removeProperty('--font-display');
  root.style.removeProperty('--font-mono');
  document.getElementById(LINK_ID)?.remove();
}

/**
 * Applies [name] (null/'' clears back to the bundled Poppins). The token
 * vars switch immediately (falling back to Poppins until the stylesheet
 * lands); resolves true once the font is actually loaded, false if the
 * Google Fonts request failed (vars are reverted in that case).
 */
export function applyCustomFont(name: string | null): Promise<boolean> {
  const root = document.documentElement;
  if (!name) {
    clearFontVars();
    return Promise.resolve(true);
  }
  document.getElementById(LINK_ID)?.remove();
  const stack = `'${name}', 'Poppins', 'Noto Sans Devanagari', system-ui, sans-serif`;
  root.style.setProperty('--font-family', stack);
  root.style.setProperty('--font-display', stack);
  root.style.setProperty('--font-mono', stack);
  const link = document.createElement('link');
  link.id = LINK_ID;
  link.rel = 'stylesheet';
  link.href = googleFontsUrl(name);
  document.head.append(link);
  return new Promise((resolve) => {
    link.onload = () => resolve(true);
    link.onerror = () => {
      clearFontVars();
      resolve(false);
    };
  });
}

/** Applies the stored custom font at startup, if one is set. */
export function initCustomFont(): void {
  const stored = getStoredCustomFont();
  if (stored) void applyCustomFont(stored);
}
