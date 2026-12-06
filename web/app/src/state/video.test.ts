// @vitest-environment happy-dom
import { beforeEach, describe, expect, it } from 'vitest';
import {
  isVideoAllowed,
  qualityLabel,
  setSuppressAutoVideo,
  setVideoEnabled,
  setVideoOverride,
  setVideoQuality,
  useVideo,
} from './video';

describe('video state', () => {
  beforeEach(() => {
    localStorage.clear();
    setVideoEnabled(true);
    setSuppressAutoVideo(false);
    setVideoOverride(null);
    setVideoQuality('auto');
  });

  it('toggles video display and persists the preference', () => {
    expect(useVideo.getState().enabled).toBe(true);
    expect(localStorage.getItem('bitchord:video-enabled')).toBeNull();

    setVideoEnabled(false);
    expect(useVideo.getState().enabled).toBe(false);
    expect(localStorage.getItem('bitchord:video-enabled')).toBe('0');

    setVideoEnabled(true);
    expect(useVideo.getState().enabled).toBe(true);
    expect(localStorage.getItem('bitchord:video-enabled')).toBeNull();
  });

  it('stores video quality choices and formats labels', () => {
    setVideoQuality(1080);
    expect(useVideo.getState().quality).toBe(1080);
    expect(localStorage.getItem('bitchord:video-quality')).toBe('1080');

    setVideoQuality('auto');
    expect(useVideo.getState().quality).toBe('auto');
    expect(localStorage.getItem('bitchord:video-quality')).toBeNull();

    expect(qualityLabel(2160)).toBe('4K');
    expect(qualityLabel(1080)).toBe('FullHD');
    expect(qualityLabel(720)).toBe('HD');
    expect(qualityLabel(480)).toBe('480p');
  });

  it('suppresses auto-video when Prefer Song is on while allowing per-track show/hide overrides', () => {
    expect(isVideoAllowed('vid-1', useVideo.getState())).toBe(true);

    setVideoOverride({ videoId: 'vid-1', show: false });
    expect(isVideoAllowed('vid-1', useVideo.getState())).toBe(false);
    expect(isVideoAllowed('vid-2', useVideo.getState())).toBe(true);

    setSuppressAutoVideo(true);
    expect(isVideoAllowed('vid-1', useVideo.getState())).toBe(false);

    setVideoOverride({ videoId: 'vid-1', show: true });
    expect(isVideoAllowed('vid-1', useVideo.getState())).toBe(true);
    expect(isVideoAllowed('vid-2', useVideo.getState())).toBe(false);

    setVideoOverride(null);
    expect(isVideoAllowed('vid-1', useVideo.getState())).toBe(false);
  });
});
