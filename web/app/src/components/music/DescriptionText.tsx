import { Globe } from 'lucide-react';
import { Fragment, useId, useState } from 'react';
import { desktop } from '@/desktop';

export type DescriptionPart =
  | { type: 'text'; value: string }
  | { type: 'link'; href: string };

const URL_PATTERN = /https?:\/\/[^\s<>"'`]+/gi;
const TRAILING_PUNCTUATION = /[.,;:!?'"\]]$/;

function trimUrlCandidate(raw: string): { href: string; trailing: string } {
  let end = raw.length;
  while (end > 0) {
    const ch = raw[end - 1]!;
    if (ch === ')' || ch === ']') {
      const openCh = ch === ')' ? '(' : '[';
      const slice = raw.slice(0, end);
      const opens = slice.split(openCh).length - 1;
      const closes = slice.split(ch).length - 1;
      if (closes > opens) {
        end--;
        continue;
      }
      break;
    }
    if (TRAILING_PUNCTUATION.test(ch)) {
      // Preserve "..." at the end of pre-truncated fallback links.
      if (ch === '.' && raw.slice(0, end).endsWith('..')) break;
      end--;
      continue;
    }
    break;
  }
  return { href: raw.slice(0, end), trailing: raw.slice(end) };
}

/** Splits a plain description string into text runs and validated HTTP(S) link parts. */
export function parseDescriptionParts(text: string): DescriptionPart[] {
  const parts: DescriptionPart[] = [];
  let lastIndex = 0;

  const pushText = (value: string) => {
    if (!value) return;
    const prev = parts[parts.length - 1];
    if (prev?.type === 'text') prev.value += value;
    else parts.push({ type: 'text', value });
  };

  for (const match of text.matchAll(URL_PATTERN)) {
    const start = match.index ?? 0;
    const { href, trailing } = trimUrlCandidate(match[0]);
    try {
      const parsed = new URL(href);
      if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') continue;
    } catch {
      continue;
    }

    let before = text.slice(lastIndex, start);
    let after = trailing;
    const openWrapper = before.at(-1);
    const closeWrapper = after[0];
    if ((openWrapper === '(' && closeWrapper === ')') || (openWrapper === '[' && closeWrapper === ']')) {
      before = before.slice(0, -1);
      if (before.length > 0 && !/\s$/.test(before)) before += ' ';
      after = after.slice(1);
    }

    pushText(before);
    parts.push({ type: 'link', href });
    pushText(after);
    lastIndex = start + match[0].length;
  }

  pushText(text.slice(lastIndex));
  return parts;
}

type LinkKind =
  | 'wikipedia'
  | 'creativecommons'
  | 'youtube'
  | 'instagram'
  | 'reddit'
  | 'spotify'
  | 'x'
  | 'web';

interface LinkMeta {
  kind: LinkKind;
  label: string;
  host: string;
}

function safeDecode(segment: string): string {
  try {
    return decodeURIComponent(segment);
  } catch {
    return segment;
  }
}

/** Resolves the platform icon kind and compact chip label for a description URL. */
export function describeLink(href: string): LinkMeta {
  let parsed: URL;
  try {
    parsed = new URL(href);
  } catch {
    return { kind: 'web', label: href, host: '' };
  }

  const host = parsed.hostname.replace(/^www\./i, '').toLowerCase();
  const cleanPath = parsed.pathname.replace(/\/+$/, '');

  if (/(^|\.)wikipedia\.org$/.test(host)) {
    const title = cleanPath.startsWith('/wiki/') ? safeDecode(cleanPath.slice('/wiki/'.length)).replace(/_/g, ' ') : '';
    return { kind: 'wikipedia', label: title ? `/ ${title}` : host, host };
  }

  if (/(^|\.)creativecommons\.org$/.test(host)) {
    const license = cleanPath.replace(/^\/licenses\//, '').replace(/\/legalcode$/, '');
    return { kind: 'creativecommons', label: license ? `/ ${license}` : host, host };
  }

  if (/(^|\.)youtube\.com$/.test(host) || host === 'youtu.be') {
    const slug = safeDecode(cleanPath.replace(/^\//, ''));
    return { kind: 'youtube', label: slug ? `/ ${slug}` : 'youtube.com', host };
  }

  if (/(^|\.)instagram\.com$/.test(host)) {
    const slug = safeDecode(cleanPath.replace(/^\//, '').split('/')[0] ?? '');
    return { kind: 'instagram', label: slug ? `/ ${slug}` : 'instagram.com', host };
  }

  if (/(^|\.)reddit\.com$/.test(host)) {
    const slug = safeDecode(cleanPath.replace(/^\/r\//, '').replace(/^\//, ''));
    return { kind: 'reddit', label: slug ? `/ ${slug}` : 'reddit.com', host };
  }

  if (/(^|\.)spotify\.com$/.test(host)) {
    const slug = safeDecode(cleanPath.replace(/^\//, ''));
    return { kind: 'spotify', label: slug ? `/ ${slug}` : 'spotify.com', host };
  }

  if (host === 'x.com' || host === 'twitter.com') {
    const slug = safeDecode(cleanPath.replace(/^\//, '').split('/')[0] ?? '');
    return { kind: 'x', label: slug ? `/ ${slug}` : host, host };
  }

  const suffix = cleanPath && cleanPath !== '/' ? safeDecode(cleanPath) : '';
  return { kind: 'web', label: `${host}${suffix}`, host };
}

function InstagramIcon() {
  const gradId = useId();
  return (
    <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
      <defs>
        <linearGradient id={gradId} x1="0%" y1="100%" x2="100%" y2="0%">
          <stop offset="0%" stopColor="#f58529" />
          <stop offset="50%" stopColor="#dd2a7b" />
          <stop offset="100%" stopColor="#515bd4" />
        </linearGradient>
      </defs>
      <rect x="1" y="1" width="14" height="14" rx="4" fill={`url(#${gradId})`} />
      <rect x="4" y="4" width="8" height="8" rx="2.3" fill="none" stroke="#fff" strokeWidth="1.2" />
      <circle cx="8" cy="8" r="1.9" fill="none" stroke="#fff" strokeWidth="1.2" />
      <circle cx="10.4" cy="5.6" r="0.65" fill="#fff" />
    </svg>
  );
}

function SiteFavicon({ host }: { host: string }) {
  const [failed, setFailed] = useState(false);
  if (!host || failed) {
    return <Globe className="size-3.5 shrink-0 text-secondary" strokeWidth={2} aria-hidden="true" />;
  }
  return (
    <img
      src={`https://www.google.com/s2/favicons?domain=${encodeURIComponent(host)}&sz=32`}
      alt=""
      referrerPolicy="no-referrer"
      className="size-3.5 shrink-0 rounded-[3px] object-contain"
      onError={() => setFailed(true)}
    />
  );
}

function LinkBadgeIcon({ kind, host }: { kind: LinkKind; host: string }) {
  switch (kind) {
    case 'wikipedia':
      return (
        <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
          <circle cx="8" cy="8" r="7.5" fill="#fff" stroke="rgba(0,0,0,0.16)" strokeWidth="0.8" />
          <path d="M2.2 5.1h2M6.6 5.1h2.7M11.8 5.1h2" stroke="#111" strokeWidth="0.95" strokeLinecap="round" />
          <path d="M3.1 5.1 5.8 11.5M7.5 5.1 10.2 11.5" stroke="#111" strokeWidth="1.35" strokeLinecap="round" strokeLinejoin="round" fill="none" />
          <path d="M5.8 11.5 8.4 5.1M10.2 11.5 12.8 5.1" stroke="#111" strokeWidth="0.95" strokeLinecap="round" strokeLinejoin="round" fill="none" />
        </svg>
      );
    case 'creativecommons':
      return (
        <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
          <circle cx="8" cy="8" r="7.5" fill="#2c2c2e" stroke="rgba(255,255,255,0.2)" strokeWidth="0.8" />
          <path d="M7.1 6.3a1.85 1.85 0 1 0 0 3.4M11 6.3a1.85 1.85 0 1 0 0 3.4" fill="none" stroke="#fff" strokeWidth="1.35" strokeLinecap="round" />
        </svg>
      );
    case 'youtube':
      return (
        <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
          <rect x="0.8" y="2.6" width="14.4" height="10.8" rx="3.2" fill="#FF0033" />
          <polygon points="6.6,5.3 11,8 6.6,10.7" fill="#fff" />
        </svg>
      );
    case 'instagram':
      return <InstagramIcon />;
    case 'reddit':
      return (
        <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
          <circle cx="8" cy="8" r="7.5" fill="#FF4500" />
          <ellipse cx="8" cy="9.2" rx="4.2" ry="3.1" fill="#fff" />
          <circle cx="6.5" cy="8.9" r="0.7" fill="#FF4500" />
          <circle cx="9.5" cy="8.9" r="0.7" fill="#FF4500" />
          <path d="M6.4 10.6c.5.45 2.7.45 3.2 0" fill="none" stroke="#FF4500" strokeWidth="0.8" strokeLinecap="round" />
          <path d="M8 6.1L8.8 3.9l1.8.4" fill="none" stroke="#fff" strokeWidth="0.9" strokeLinecap="round" strokeLinejoin="round" />
          <circle cx="11" cy="4.4" r="0.85" fill="#fff" />
        </svg>
      );
    case 'spotify':
      return (
        <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
          <circle cx="8" cy="8" r="7.5" fill="#1DB954" />
          <path d="M4.5 6.4c2.4-.7 5.2-.5 7.3.6" fill="none" stroke="#111" strokeWidth="1.2" strokeLinecap="round" />
          <path d="M5 8.4c2-.5 4.3-.3 6 .6" fill="none" stroke="#111" strokeWidth="1.1" strokeLinecap="round" />
          <path d="M5.6 10.3c1.5-.4 3.3-.2 4.6.5" fill="none" stroke="#111" strokeWidth="1" strokeLinecap="round" />
        </svg>
      );
    case 'x':
      return (
        <svg viewBox="0 0 16 16" className="size-3.5 shrink-0" aria-hidden="true">
          <circle cx="8" cy="8" r="7.5" fill="#111" stroke="rgba(255,255,255,0.22)" strokeWidth="0.8" />
          <path d="M5.1 4.8h1.5l1.9 2.6 2.2-2.6h1.1L9.1 8l2.9 3.9h-1.5L8.4 9.1l-2.4 2.8H4.9l2.9-3.4-2.7-3.7z" fill="#fff" />
        </svg>
      );
    case 'web':
      return <SiteFavicon host={host} />;
  }
}

/**
 * Renders description text with inline rounded-pill chips for external links
 * (Wikipedia, social handles, and web URLs) that open in the system browser.
 */
export function DescriptionText({ text }: { text: string }) {
  const parts = parseDescriptionParts(text);
  return (
    <>
      {parts.map((part, i) => {
        if (part.type === 'text') {
          return <Fragment key={i}>{part.value}</Fragment>;
        }
        const meta = describeLink(part.href);
        return (
          <a
            key={`${i}-${part.href}`}
            href={part.href}
            target="_blank"
            rel="noopener noreferrer"
            title={part.href}
            className="inline-flex max-w-full items-center gap-1.5 rounded-pill bg-quinary px-2 py-[1px] align-[-2px] text-[12px] leading-[16px] font-medium text-primary no-underline transition-colors duration-120 hover:bg-quaternary"
            onClick={(e) => {
              e.stopPropagation();
              if (desktop?.openExternal) {
                e.preventDefault();
                desktop.openExternal(part.href);
              }
            }}
          >
            <LinkBadgeIcon kind={meta.kind} host={meta.host} />
            <span className="truncate max-w-[240px]">{meta.label}</span>
          </a>
        );
      })}
    </>
  );
}
