import { create } from 'zustand';
import { persist } from 'zustand/middleware';

export type IndianLanguageId =
  | 'hindi'
  | 'bengali'
  | 'punjabi'
  | 'tamil'
  | 'telugu'
  | 'malayalam'
  | 'kannada'
  | 'marathi'
  | 'indie'
  | 'classical';

export interface IndianLanguageOption {
  id: IndianLanguageId;
  label: string;
  native: string;
  query: string;
}

export const INDIAN_LANGUAGES: readonly IndianLanguageOption[] = [
  { id: 'hindi', label: 'Hindi', native: 'हिन्दी', query: 'Hindi top hits bollywood' },
  { id: 'bengali', label: 'Bengali', native: 'বাংলা', query: 'Bengali modern hits Rabindra Sangeet' },
  { id: 'punjabi', label: 'Punjabi', native: 'ਪੰਜਾਬੀ', query: 'Punjabi top hits' },
  { id: 'tamil', label: 'Tamil', native: 'தமிழ்', query: 'Tamil top hits' },
  { id: 'telugu', label: 'Telugu', native: 'తెలుగు', query: 'Telugu top hits' },
  { id: 'malayalam', label: 'Malayalam', native: 'മലയാളം', query: 'Malayalam top hits' },
  { id: 'kannada', label: 'Kannada', native: 'ಕನ್ನಡ', query: 'Kannada top hits' },
  { id: 'marathi', label: 'Marathi', native: 'मराठी', query: 'Marathi top hits' },
  { id: 'indie', label: 'Indie India', native: 'I-Pop', query: 'Indian indie pop acoustic' },
  { id: 'classical', label: 'Classical & Sufi', native: 'शास्त्रीय', query: 'Hindustani classical raga sufi ghazal' },
];

export interface IndiaChartHub {
  id: string;
  title: string;
  subtitle: string;
  query: string;
}

export const INDIA_CHART_HUBS: readonly IndiaChartHub[] = [
  { id: 'india-top-50', title: 'India Top 50', subtitle: 'National Trending Hits', query: 'Top 50 India songs' },
  { id: 'bollywood-hits', title: 'Bollywood Now', subtitle: 'Latest Film Soundtracks', query: 'Bollywood latest hit songs' },
  { id: 'bengali-modern', title: 'Bengali Film & Indie', subtitle: 'Kolkata & Rabindra Sangeet', query: 'Bengali new hit songs Kolkata indie' },
  { id: 'punjabi-wave', title: 'Punjabi Wave', subtitle: 'Punjabi Pop & Hip-Hop', query: 'Punjabi trending hits' },
  { id: 'i-pop-indie', title: 'I-Pop & Indie India', subtitle: 'Independent Indian Artists', query: 'Indian indie pop trending' },
  { id: 'sufi-ghazal', title: 'Sufi & Ghazal', subtitle: 'Timeless Acoustic & Soul', query: 'Sufi ghazal Hindi Urdu classics' },
  { id: 'classical-raga', title: 'Hindustani & Carnatic', subtitle: 'Instrumental & Vocal Ragas', query: 'Hindustani Carnatic classical raga' },
  { id: 'south-hits', title: 'South India Hits', subtitle: 'Tamil, Telugu & Malayalam', query: 'Tamil Telugu Malayalam hit songs' },
];

export type StorefrontPreference = 'in' | 'auto';

interface IndiaMusicState {
  storefront: StorefrontPreference;
  languages: IndianLanguageId[];
  jiosaavnLyrics: boolean;
  setStorefront: (storefront: StorefrontPreference) => void;
  toggleLanguage: (lang: IndianLanguageId) => void;
  setJioSaavnLyrics: (enabled: boolean) => void;
}

export const useIndiaMusic = create<IndiaMusicState>()(
  persist(
    (set) => ({
      storefront: 'in',
      languages: ['hindi', 'bengali', 'punjabi', 'indie'],
      jiosaavnLyrics: true,
      setStorefront: (storefront) => set({ storefront }),
      toggleLanguage: (lang) =>
        set((s) => {
          const exists = s.languages.includes(lang);
          const next = exists ? s.languages.filter((l) => l !== lang) : [...s.languages, lang];
          return { languages: next.length > 0 ? next : [lang] };
        }),
      setJioSaavnLyrics: (jiosaavnLyrics) => set({ jiosaavnLyrics }),
    }),
    { name: 'bitchord:india-music', version: 1 },
  ),
);

/** Effective 2-letter storefront code (defaults to 'in' when India mode is active). */
export function getEffectiveStorefront(): string {
  const pref = useIndiaMusic.getState().storefront;
  if (pref === 'in') return 'in';
  const region = typeof navigator === 'undefined' ? '' : (navigator.language.split('-')[1] ?? '');
  return /^[a-z]{2}$/i.test(region) ? region.toLowerCase() : 'in';
}
