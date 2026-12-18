import { EventEmitter } from 'node:events';
import { afterEach, describe, expect, it, vi } from 'vitest';

const execFile = vi.fn();
vi.mock('node:child_process', () => ({ execFile }));
vi.mock('electron', () => ({
  app: {
    getAppMetrics: () => [{ pid: 101 }, { pid: 202 }, { pid: 303, name: 'Audio Service', serviceName: 'audio.mojom.AudioService' }],
  },
}));
const { releaseMemoryWhileHidden } = await import('./memory');

const realPlatform = process.platform;
const onPlatform = (platform: NodeJS.Platform) => Object.defineProperty(process, 'platform', { value: platform });

function fakeWindow() {
  const window = Object.assign(new EventEmitter(), { webContents: { setBackgroundThrottling: vi.fn() } });
  releaseMemoryWhileHidden(window as never);
  return window;
}

afterEach(() => {
  onPlatform(realPlatform);
  execFile.mockClear();
});

describe('releaseMemoryWhileHidden', () => {
  it('lets the page go to the background while minimised or hidden, and back when shown', () => {
    onPlatform('linux');
    const window = fakeWindow();
    const throttling = window.webContents.setBackgroundThrottling;

    window.emit('minimize');
    expect(throttling).toHaveBeenLastCalledWith(true);
    window.emit('restore');
    expect(throttling).toHaveBeenLastCalledWith(false);
    window.emit('hide');
    expect(throttling).toHaveBeenLastCalledWith(true);
    window.emit('show');
    expect(throttling).toHaveBeenLastCalledWith(false);
  });

  it("trims every app process's memory on Windows, with PowerShell from System32", () => {
    onPlatform('win32');
    fakeWindow().emit('minimize');

    expect(execFile).toHaveBeenCalledTimes(1);
    const [program, args] = execFile.mock.calls[0]!;
    expect(program).toMatch(/[\\/]System32[\\/]WindowsPowerShell[\\/]v1\.0[\\/]powershell\.exe$/i);
    expect(args.at(-1)).toContain('foreach ($id in 101,202)');
    expect(args.at(-1)).not.toContain('303');
  });

  it('trims nothing elsewhere', () => {
    onPlatform('darwin');
    fakeWindow().emit('minimize');
    expect(execFile).not.toHaveBeenCalled();
  });
});
