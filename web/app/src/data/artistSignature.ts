import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import { getBridge } from '@/extension/bridge';
import { lyricsGet } from '@/lyrics/http';
import { normalized } from './apple/artistPage';

export const MAX_SIGNATURE_API_URL_LENGTH = 500;
const USER_AGENT = 'BitChord/1.10.0 (Desktop; +https://github.com/kushagrasinghx/BitChord)';
const PAPER_LUMINANCE = 0.92;
const SCAN_WHITE_FRACTION = 0.55;

export interface ArtistSignature {
  imageUrl: string;
  aspect: number;
  format: string;
}

export function normalizeSignatureApiUrl(raw: string): string {
  return raw.trim().replace(/\/+$/, '').slice(0, MAX_SIGNATURE_API_URL_LENGTH);
}

export function isValidSignatureApiUrl(baseUrl: string): boolean {
  const base = normalizeSignatureApiUrl(baseUrl);
  return base.startsWith('http://') || base.startsWith('https://');
}

export function effectiveSignatureBaseUrl(enabled: boolean, baseUrl: string): string | null {
  if (!enabled) return null;
  const base = normalizeSignatureApiUrl(baseUrl);
  return isValidSignatureApiUrl(base) ? base : null;
}

export const useArtistSignatureSettings = create<{
  enabled: boolean;
  apiUrl: string;
  setEnabled: (on: boolean) => void;
  setApiUrl: (url: string) => void;
  hydrate: (patch: { enabled?: boolean; apiUrl?: string }) => void;
}>()(
  persist(
    (set) => ({
      enabled: false,
      apiUrl: '',
      setEnabled: (enabled) => set({ enabled }),
      setApiUrl: (raw) => set({ apiUrl: normalizeSignatureApiUrl(raw) }),
      hydrate: (patch) =>
        set((s) => ({
          enabled: typeof patch.enabled === 'boolean' ? patch.enabled : s.enabled,
          apiUrl: typeof patch.apiUrl === 'string' ? normalizeSignatureApiUrl(patch.apiUrl) : s.apiUrl,
        })),
    }),
    { name: 'bitchord:signature', version: 1 },
  ),
);

interface RawSignature {
  asset?: string | { url?: string; format?: string; width?: number; height?: number };
  url?: string;
  original_url?: string;
  originalUrl?: string;
  format?: string;
  width?: number;
  height?: number;
  verification?: string;
  license?: { status?: string };
}

function extractUrl(sig: RawSignature): string | null {
  const candidates = [
    typeof sig.asset === 'object' && sig.asset !== null ? sig.asset.url : undefined,
    typeof sig.asset === 'string' ? sig.asset : undefined,
    sig.url,
    sig.original_url,
    sig.originalUrl,
  ];
  for (const candidate of candidates) {
    if (typeof candidate === 'string' && candidate.startsWith('http')) return candidate;
  }
  return null;
}

function extractFormat(sig: RawSignature, url: string): string {
  const assetFormat = typeof sig.asset === 'object' && sig.asset !== null ? sig.asset.format : undefined;
  const raw = (assetFormat ?? sig.format ?? '').trim().toLowerCase();
  if (raw) return raw;
  const cleanUrl = url.split('?')[0] ?? url;
  const lastDot = cleanUrl.lastIndexOf('.');
  return lastDot >= 0 ? cleanUrl.slice(lastDot + 1).toLowerCase() : '';
}

function extractDimensions(sig: RawSignature): { width: number | null; height: number | null } {
  const asset = typeof sig.asset === 'object' && sig.asset !== null ? sig.asset : null;
  const rawW = typeof sig.width === 'number' && sig.width > 0 ? sig.width : asset?.width;
  const rawH = typeof sig.height === 'number' && sig.height > 0 ? sig.height : asset?.height;
  return {
    width: typeof rawW === 'number' && rawW > 0 ? rawW : null,
    height: typeof rawH === 'number' && rawH > 0 ? rawH : null,
  };
}

function extractAspect(sig: RawSignature): number {
  const { width, height } = extractDimensions(sig);
  return width !== null && height !== null ? width / height : 2.5;
}

function extractArea(sig: RawSignature): number {
  const { width, height } = extractDimensions(sig);
  return width !== null && height !== null ? width * height : 0;
}

function rankSignature(sig: RawSignature, url: string): number {
  const status = (sig.license?.status ?? '').toLowerCase();
  const license = status === 'known' ? 2 : status === 'requires_review' ? 1 : 0;
  const format = extractFormat(sig, url);
  const formatScore = format === 'svg' ? 2 : format === 'png' ? 1 : 0;
  const verification = (sig.verification ?? '').toLowerCase();
  const verificationScore =
    verification === 'artist_verified' ? 3 : verification === 'verified' ? 2 : verification === 'unverified' ? 1 : 0;
  const panoramic = extractAspect(sig) >= 1.4 ? 1 : 0;
  return license * 1000 + formatScore * 100 + verificationScore * 10 + panoramic;
}

/**
 * Mirrors Android's ArtistSignatureRepository.parse(): ranks by license, SVG
 * preference, verification, and panoramic aspect ratio. Returns null on
 * ambiguous `matches[]` responses instead of guessing.
 */
export function parseArtistSignature(body: string): ArtistSignature | null {
  let root: { signatures?: unknown; matches?: unknown };
  try {
    root = JSON.parse(body) as { signatures?: unknown; matches?: unknown };
  } catch {
    return null;
  }
  if (!Array.isArray(root?.signatures)) {
    if (Array.isArray(root?.matches)) return null;
    return null;
  }

  let best: ArtistSignature | null = null;
  let bestScore = -Infinity;
  let bestArea = -1;

  for (const item of root.signatures) {
    if (!item || typeof item !== 'object') continue;
    const sig = item as RawSignature;
    const url = extractUrl(sig);
    if (!url) continue;
    const score = rankSignature(sig, url);
    const area = extractArea(sig);
    if (best === null || score > bestScore || (score === bestScore && area > bestArea)) {
      bestScore = score;
      bestArea = area;
      best = {
        imageUrl: url,
        aspect: extractAspect(sig),
        format: extractFormat(sig, url),
      };
    }
  }
  return best;
}

/** `true` when `GET base/v1/health` responds 2xx. Never throws. */
export async function checkSignatureHealth(rawUrl: string): Promise<boolean> {
  const base = normalizeSignatureApiUrl(rawUrl);
  if (!isValidSignatureApiUrl(base)) return false;
  const body = await lyricsGet(`${base}/v1/health`, { patient: true });
  return body !== null;
}

export async function fetchArtistSignature(artistName: string, baseUrl: string): Promise<ArtistSignature | null> {
  const base = normalizeSignatureApiUrl(baseUrl);
  if (!isValidSignatureApiUrl(base) || !artistName.trim()) return null;
  const body = await lyricsGet(`${base}/v1/signatures?artist=${encodeURIComponent(artistName.trim())}`, {
    patient: true,
  });
  return body ? parseArtistSignature(body) : null;
}

/** Looks up the artist's handwritten signature when enabled & configured. */
export function useArtistSignature(artistName: string | undefined): ArtistSignature | null {
  const enabled = useArtistSignatureSettings((s) => s.enabled);
  const apiUrl = useArtistSignatureSettings((s) => s.apiUrl);
  const baseUrl = effectiveSignatureBaseUrl(enabled, apiUrl);
  const key = artistName ? normalized(artistName) : '';

  const query = useQuery({
    queryKey: ['artist-signature', key, baseUrl],
    queryFn: () => fetchArtistSignature(artistName!, baseUrl!),
    enabled: Boolean(artistName && baseUrl && key),
    staleTime: Infinity,
    gcTime: 30 * 60_000,
    // Bounded retries for self-hosted cold starts (e.g. Render free tier).
    retry: (count, error) => !(error instanceof Error && error.name === 'AbortError') && count < 3,
    retryDelay: (attempt) => [2000, 5000, 10000][attempt] ?? 10000,
  });

  return query.data ?? null;
}

async function fetchSignatureBlob(url: string, format: string): Promise<Blob | null> {
  const bridge = getBridge();
  if (bridge) {
    try {
      const response = await bridge.call(
        'lyrics.fetch',
        { url, headers: { 'User-Agent': USER_AGENT } },
        { timeoutMs: 15_000 },
      );
      if (response.status >= 200 && response.status < 300) {
        if (response.bodyEncoding === 'base64') {
          const bin = atob(response.body);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
          return new Blob([bytes], { type: format === 'svg' ? 'image/svg+xml' : 'image/png' });
        }
        return new Blob([response.body], { type: format === 'svg' ? 'image/svg+xml' : 'text/plain' });
      }
    } catch {
      // Fall through to direct fetch when bridge isn't permitted or unavailable.
    }
  }

  try {
    const response = await fetch(url, { referrerPolicy: 'no-referrer' });
    if (!response.ok) return null;
    return await response.blob();
  } catch {
    return null;
  }
}

/**
 * Ports Android's SignatureInkTransformation: turns dark ink on white paper
 * scans into transparent strokes (white on dark heroes, near-black on light).
 */
async function transformRasterInk(blob: Blob, darkSurface: boolean): Promise<Blob> {
  const bitmap = await createImageBitmap(blob).catch(() => null);
  if (!bitmap) return blob;

  try {
    const { width, height } = bitmap;
    if (width <= 0 || height <= 0) return blob;
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    if (!ctx) return blob;

    ctx.drawImage(bitmap, 0, 0);
    const image = ctx.getImageData(0, 0, width, height);
    const { data } = image;
    const pixelCount = width * height;
    let paper = 0;

    for (let i = 0; i < data.length; i += 4) {
      const lum = (0.299 * data[i]! + 0.587 * data[i + 1]! + 0.114 * data[i + 2]!) / 255;
      if (lum >= PAPER_LUMINANCE) paper++;
    }
    if (paper / pixelCount < SCAN_WHITE_FRACTION) return blob;

    const rgb = darkSurface ? 255 : 20;
    for (let i = 0; i < data.length; i += 4) {
      const inAlpha = data[i + 3]! / 255;
      if (inAlpha <= 0) continue;
      const lum = (0.299 * data[i]! + 0.587 * data[i + 1]! + 0.114 * data[i + 2]!) / 255;
      const darkness = 1 - lum;
      if (darkness <= 0) {
        data[i + 3] = 0;
        continue;
      }
      data[i] = rgb;
      data[i + 1] = rgb;
      data[i + 2] = rgb;
      data[i + 3] = Math.max(0, Math.min(255, Math.round(darkness * inAlpha * 255)));
    }

    ctx.putImageData(image, 0, 0);
    return await new Promise<Blob>((resolve) => {
      canvas.toBlob((out) => resolve(out ?? blob), 'image/png');
    });
  } finally {
    bitmap.close();
  }
}

/** Fetches the signature image cleanly (handling Wikimedia User-Agent + raster paper cleanup). */
export function usePreparedSignatureSrc(
  signature: ArtistSignature | null,
  darkSurface: boolean,
): { src: string | null; isSvg: boolean } {
  const [src, setSrc] = useState<string | null>(null);
  const isSvg = signature?.format === 'svg';

  useEffect(() => {
    if (!signature) {
      setSrc(null);
      return;
    }

    let cancelled = false;
    let objectUrl: string | null = null;
    setSrc(null);

    void (async () => {
      const blob = await fetchSignatureBlob(signature.imageUrl, signature.format);
      if (cancelled) return;
      if (!blob) {
        // Fallback to raw URL in case browser image tag can load it directly.
        setSrc(signature.imageUrl);
        return;
      }
      const processed = signature.format === 'svg' ? blob : await transformRasterInk(blob, darkSurface);
      if (cancelled) return;
      objectUrl = URL.createObjectURL(processed);
      setSrc(objectUrl);
    })();

    return () => {
      cancelled = true;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [signature?.imageUrl, signature?.format, darkSurface]);

  return { src, isSvg };
}
