// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DescriptionText, describeLink, parseDescriptionParts } from './DescriptionText';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

describe('parseDescriptionParts', () => {
  it('strips enclosing parentheses around link URLs while preserving balanced parens inside the URL and trailing punctuation', () => {
    const parts = parseDescriptionParts(
      'From Wikipedia (https://en.wikipedia.org/wiki/Hybrid_Theory_(album)) and https://example.com/bio.',
    );
    expect(parts).toEqual([
      { type: 'text', value: 'From Wikipedia ' },
      { type: 'link', href: 'https://en.wikipedia.org/wiki/Hybrid_Theory_(album)' },
      { type: 'text', value: ' and ' },
      { type: 'link', href: 'https://example.com/bio' },
      { type: 'text', value: '.' },
    ]);
  });

  it('keeps parentheses when they enclose more than just the URL', () => {
    const parts = parseDescriptionParts('More info (see https://example.com/bio for details)');
    expect(parts).toEqual([
      { type: 'text', value: 'More info (see ' },
      { type: 'link', href: 'https://example.com/bio' },
      { type: 'text', value: ' for details)' },
    ]);
  });
});

describe('describeLink', () => {
  it('formats Wikipedia, social platforms, and generic URLs', () => {
    expect(describeLink('https://en.wikipedia.org/wiki/Justin_Bieber')).toEqual({
      kind: 'wikipedia',
      label: '/ Justin Bieber',
      host: 'en.wikipedia.org',
    });
    expect(describeLink('https://www.youtube.com/@indiasgotlatentofficial')).toEqual({
      kind: 'youtube',
      label: '/ @indiasgotlatentofficial',
      host: 'youtube.com',
    });
    expect(describeLink('https://www.instagram.com/indiasgotlatent')).toEqual({
      kind: 'instagram',
      label: '/ indiasgotlatent',
      host: 'instagram.com',
    });
    expect(describeLink('https://www.reddit.com/r/indiasgotlatent')).toEqual({
      kind: 'reddit',
      label: '/ indiasgotlatent',
      host: 'reddit.com',
    });
    expect(describeLink('https://creativecommons.org/licenses/by-sa/3.0/legalcode')).toEqual({
      kind: 'creativecommons',
      label: '/ by-sa/3.0',
      host: 'creativecommons.org',
    });
    expect(describeLink('https://www.radiohead.com/deadairspace')).toEqual({
      kind: 'web',
      label: 'radiohead.com/deadairspace',
      host: 'radiohead.com',
    });
  });
});

describe('DescriptionText', () => {
  it('renders rounded pill links without surrounding brackets and opens externally', () => {
    act(() =>
      root.render(
        <p>
          <DescriptionText text="From Wikipedia (https://en.wikipedia.org/wiki/Justin_Bieber)" />
        </p>,
      ),
    );

    const p = host.querySelector('p')!;
    const anchor = p.querySelector<HTMLAnchorElement>('a');
    expect(anchor).not.toBeNull();
    expect(anchor!.href).toBe('https://en.wikipedia.org/wiki/Justin_Bieber');
    expect(anchor!.target).toBe('_blank');
    expect(anchor!.rel).toContain('noopener');
    expect(anchor!.className).toContain('rounded-pill');
    expect(anchor!.querySelector('span')?.textContent).toBe('/ Justin Bieber');
    expect(anchor!.querySelector('svg')).not.toBeNull();
    expect(p.textContent).toBe('From Wikipedia / Justin Bieber');
  });

  it('uses the site favicon for generic links and falls back to a globe icon on error', () => {
    act(() =>
      root.render(
        <p>
          <DescriptionText text="Visit https://radiohead.com" />
        </p>,
      ),
    );

    const img = host.querySelector<HTMLImageElement>('a img');
    expect(img).not.toBeNull();
    expect(img!.src).toContain('domain=radiohead.com');

    act(() => {
      img!.dispatchEvent(new Event('error'));
    });

    expect(host.querySelector('a img')).toBeNull();
    expect(host.querySelector('a svg')).not.toBeNull();
  });
});
