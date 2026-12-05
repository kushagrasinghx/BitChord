/**
 * Which audio rendition the engine streams. YouTube Music's best is Opus at
 * up to ~160 kbps (itag 251); there is no lossless rendition to pick.
 */
export type AudioQuality = 'high' | 'saver';

let quality: AudioQuality = 'high';

export const audioQuality = () => quality;
export function setAudioQuality(next: AudioQuality): void {
  quality = next;
}
