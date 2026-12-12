import type { LyricLine } from './model';

const INDIC_RE = /[\u0900-\u0A7F]/;

export function hasIndicScript(lines: readonly LyricLine[]): boolean {
  return lines.some((l) => INDIC_RE.test(l.text));
}

// Devanagari (U+0900–U+097F)
const DEVA_VOWELS: Record<string, string> = {
  'अ': 'a', 'आ': 'aa', 'इ': 'i', 'ई': 'ee', 'उ': 'u', 'ऊ': 'oo',
  'ऋ': 'ri', 'ए': 'e', 'ऐ': 'ai', 'ओ': 'o', 'औ': 'au', 'अं': 'am', 'अः': 'ah',
  'ऑ': 'o', 'ऍ': 'e',
};
const DEVA_MATRAS: Record<string, string> = {
  'ा': 'a', 'ि': 'i', 'ी': 'ee', 'ु': 'u', 'ू': 'oo',
  'ृ': 'ri', 'े': 'e', 'ै': 'ai', 'ो': 'o', 'ौ': 'au',
  'ॉ': 'o', 'ॅ': 'e', 'ं': 'n', 'ँ': 'n', 'ः': 'h',
  '्': '',
};
const DEVA_CONSONANTS: Record<string, string> = {
  'क': 'k', 'ख': 'kh', 'ग': 'g', 'घ': 'gh', 'ङ': 'ng',
  'च': 'ch', 'छ': 'chh', 'ज': 'j', 'झ': 'jh', 'ञ': 'ny',
  'ट': 't', 'ठ': 'th', 'ड': 'd', 'ढ': 'dh', 'ण': 'n',
  'त': 't', 'थ': 'th', 'द': 'd', 'ध': 'dh', 'न': 'n',
  'प': 'p', 'फ': 'ph', 'ब': 'b', 'भ': 'bh', 'म': 'm',
  'य': 'y', 'र': 'r', 'ल': 'l', 'व': 'v', 'श': 'sh',
  'ष': 'sh', 'स': 's', 'ह': 'h', 'ळ': 'l',
  'क़': 'q', 'ख़': 'kh', 'ग़': 'gh', 'ज़': 'z', 'ड़': 'r', 'ढ़': 'rh', 'फ़': 'f', 'य़': 'y',
};

// Bengali (U+0980–U+09FF)
const BENG_VOWELS: Record<string, string> = {
  'অ': 'o', 'আ': 'aa', 'ই': 'i', 'ঈ': 'ee', 'উ': 'u', 'ঊ': 'oo',
  'ঋ': 'ri', 'এ': 'e', 'ঐ': 'oi', 'ও': 'o', 'ঔ': 'ou',
};
const BENG_MATRAS: Record<string, string> = {
  'া': 'a', 'ি': 'i', 'ী': 'ee', 'ু': 'u', 'ূ': 'oo',
  'ৃ': 'ri', 'ে': 'e', 'ৈ': 'oi', 'ো': 'o', 'ৌ': 'ou',
  'ং': 'ng', 'ঁ': 'n', 'ঃ': 'h', '্': '',
};
const BENG_CONSONANTS: Record<string, string> = {
  'ক': 'k', 'খ': 'kh', 'গ': 'g', 'ঘ': 'gh', 'ঙ': 'ng',
  'চ': 'ch', 'ছ': 'chh', 'জ': 'j', 'ঝ': 'jh', 'ঞ': 'n',
  'ট': 't', 'ঠ': 'th', 'ড': 'd', 'ঢ': 'dh', 'ণ': 'n',
  'ত': 't', 'থ': 'th', 'দ': 'd', 'ধ': 'dh', 'ন': 'n',
  'প': 'p', 'ফ': 'ph', 'ব': 'b', 'ভ': 'bh', 'ম': 'm',
  'য': 'j', 'র': 'r', 'ল': 'l', 'শ': 'sh', 'ষ': 'sh',
  'স': 's', 'হ': 'h', 'ড়': 'r', 'ঢ়': 'rh', 'য়': 'y', 'ৎ': 't',
};

// Gurmukhi (U+0A00–U+0A7F)
const GURU_VOWELS: Record<string, string> = {
  'ਅ': 'a', 'ਆ': 'aa', 'ਇ': 'i', 'ਈ': 'ee', 'ਉ': 'u', 'ਊ': 'oo',
  'ਏ': 'e', 'ਐ': 'ai', 'ਓ': 'o', 'ਔ': 'au',
};
const GURU_MATRAS: Record<string, string> = {
  'ਾ': 'a', 'ਿ': 'i', 'ੀ': 'ee', 'ੁ': 'u', 'ੂ': 'oo',
  'ੇ': 'e', 'ੈ': 'ai', 'ੋ': 'o', 'ੌ': 'au',
  'ਂ': 'n', 'ੰ': 'n', 'ੱ': '', '੍': '',
};
const GURU_CONSONANTS: Record<string, string> = {
  'ਕ': 'k', 'ਖ': 'kh', 'ਗ': 'g', 'ਘ': 'gh', 'ਙ': 'ng',
  'ਚ': 'ch', 'ਛ': 'chh', 'ਜ': 'j', 'ਝ': 'jh', 'ਞ': 'ny',
  'ਟ': 't', 'ਠ': 'th', 'ਡ': 'd', 'ਢ': 'dh', 'ਣ': 'n',
  'ਤ': 't', 'ਥ': 'th', 'ਦ': 'd', 'ਧ': 'dh', 'ਨ': 'n',
  'ਪ': 'p', 'ਫ': 'ph', 'ਬ': 'b', 'ਭ': 'bh', 'ਮ': 'm',
  'ਯ': 'y', 'ਰ': 'r', 'ਲ': 'l', 'ਵ': 'v', 'ਸ਼': 'sh',
  'ਸ': 's', 'ਹ': 'h', 'ਖ਼': 'kh', 'ਗ਼': 'gh', 'ਜ਼': 'z', 'ਫ਼': 'f', 'ਲ਼': 'l',
};

const DIGITS: Record<string, string> = {
  '०': '0', '१': '1', '२': '2', '३': '3', '४': '4', '५': '5', '६': '6', '७': '7', '८': '8', '९': '9',
  '০': '0', '১': '1', '২': '2', '৩': '3', '৪': '4', '৫': '5', '৬': '6', '৭': '7', '৮': '8', '৯': '9',
  '੦': '0', '੧': '1', '੨': '2', '੩': '3', '੪': '4', '੫': '5', '੬': '6', '੭': '7', '੮': '8', '੯': '9',
};

function romanizeWord(word: string): string {
  if (!INDIC_RE.test(word)) return word;
  const chars = [...word];
  let out = '';

  for (let i = 0; i < chars.length; i++) {
    const ch = chars[i]!;
    const next = chars[i + 1];

    // Check 2-char nukta consonants (Devanagari/Bengali/Gurmukhi)
    const pair = next === '़' || next === '਼' ? ch + next : null;
    if (pair) {
      const c = DEVA_CONSONANTS[pair] ?? BENG_CONSONANTS[pair] ?? GURU_CONSONANTS[pair];
      if (c !== undefined) {
        i++;
        const after = chars[i + 1];
        const hasMatra = after !== undefined && (DEVA_MATRAS[after] !== undefined || BENG_MATRAS[after] !== undefined || GURU_MATRAS[after] !== undefined);
        const isLast = i === chars.length - 1;
        out += c + (hasMatra || isLast ? '' : 'a');
        continue;
      }
    }

    if (DIGITS[ch]) {
      out += DIGITS[ch];
      continue;
    }

    const vowel = DEVA_VOWELS[ch] ?? BENG_VOWELS[ch] ?? GURU_VOWELS[ch];
    if (vowel !== undefined) {
      out += vowel;
      continue;
    }

    const matra = DEVA_MATRAS[ch] ?? BENG_MATRAS[ch] ?? GURU_MATRAS[ch];
    if (matra !== undefined) {
      out += matra;
      continue;
    }

    const cons = DEVA_CONSONANTS[ch] ?? BENG_CONSONANTS[ch] ?? GURU_CONSONANTS[ch];
    if (cons !== undefined) {
      const hasMatra =
        next !== undefined &&
        (DEVA_MATRAS[next] !== undefined || BENG_MATRAS[next] !== undefined || GURU_MATRAS[next] !== undefined);
      const isLast = i === chars.length - 1;
      const inherent = BENG_CONSONANTS[ch] !== undefined ? 'o' : 'a';
      out += cons + (hasMatra || isLast ? '' : inherent);
      continue;
    }

    if (ch === '।') {
      out += '.';
      continue;
    }
    out += ch;
  }

  return out;
}

export function romanizeText(text: string): string {
  if (!INDIC_RE.test(text)) return text;
  return text
    .split(/(\s+)/)
    .map((part) => (/\s+/.test(part) ? part : romanizeWord(part)))
    .join('');
}

function romanizeLine(l: LyricLine): LyricLine {
  return {
    ...l,
    text: romanizeText(l.text),
    words: l.words.map((w) => ({ ...w, text: romanizeText(w.text) })),
    background: l.background ? romanizeLine(l.background) : null,
  };
}

export function romanizeLines(lines: readonly LyricLine[]): LyricLine[] {
  return lines.map(romanizeLine);
}
