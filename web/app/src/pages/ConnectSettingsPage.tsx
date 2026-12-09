import { Copy, KeyRound, Laptop, RefreshCw, Smartphone, Trash2, Wifi } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { desktop, useConnectActions, useDesktopConnect } from '@/desktop';
import { encodeQrCode, qrMatrixToSvgPath } from '@/lib/qrcode';
import { copyText, toast } from '@/state/toast';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const QUIET_ZONE = 4;

function QrCard({ link }: { link: string }) {
  const encoded = useMemo(() => {
    const matrix = encodeQrCode(link);
    if (!matrix) return null;
    const viewSize = matrix.size + QUIET_ZONE * 2;
    return { viewSize, path: qrMatrixToSvgPath(matrix, QUIET_ZONE) };
  }, [link]);

  if (!encoded) return null;
  return (
    <div className="flex flex-col items-center gap-3 px-4 py-5">
      <div className="rounded-[16px] bg-white p-3 shadow-[0_6px_24px_rgb(0_0_0/0.25)]">
        <svg
          viewBox={`0 0 ${encoded.viewSize} ${encoded.viewSize}`}
          className="block size-[188px]"
          shapeRendering="crispEdges"
          role="img"
          aria-label="BitChord LAN Connect pairing QR code"
        >
          <rect width={encoded.viewSize} height={encoded.viewSize} fill="#ffffff" />
          <path d={encoded.path} fill="#111111" />
        </svg>
      </div>
      <p className="max-w-[360px] text-center type-callout text-secondary">
        Scan in BitChord Android under Output → Connect to PC, or enter the IP address and PIN manually.
      </p>
    </div>
  );
}

/** Settings -> LAN Connect: Spotify Connect-style remote control over local Wi-Fi or VPN. */
export default function ConnectSettingsPage() {
  const { data: snap } = useDesktopConnect();
  const actions = useConnectActions();

  const [deviceName, setDeviceName] = useState('');
  const [pinInput, setPinInput] = useState('');
  const [pinError, setPinError] = useState<string | null>(null);

  useEffect(() => {
    if (snap?.deviceName) setDeviceName(snap.deviceName);
  }, [snap?.deviceName]);

  useEffect(() => {
    if (snap?.pin) {
      setPinInput(snap.pin);
      setPinError(null);
    }
  }, [snap?.pin]);

  if (!desktop?.connect) {
    return (
      <div className={settingsUi.centered}>
        <PageHeader title="LAN Connect" back fallback="/settings" />
        <div className={settingsUi.body}>
          <p className={settingsUi.footer}>LAN Connect is available in the BitChord desktop app.</p>
        </div>
      </div>
    );
  }

  const primaryHost = snap?.addresses[0] ?? null;
  const statusLine = snap?.lastError
    ? `Error: ${snap.lastError}`
    : !snap
      ? 'Loading…'
      : !snap.enabled
        ? 'Remote control is turned off.'
        : snap.running
          ? `Listening on ${primaryHost ?? '0.0.0.0'}:${snap.port} · ${snap.mdnsActive ? 'mDNS active' : 'manual IP only'}`
          : 'Starting server…';

  const saveDeviceName = async () => {
    const res = await actions.setDeviceName.mutateAsync(deviceName);
    if (res.ok) toast('Device name saved');
    else toast(res.error ?? 'Could not save device name');
  };

  const savePin = async () => {
    const res = await actions.setCustomPin.mutateAsync(pinInput);
    if (res.ok) {
      setPinError(null);
      toast('Pairing PIN updated');
    } else {
      setPinError(res.error ?? 'PIN must be 4 to 6 digits (0-9).');
    }
  };

  const regeneratePin = async () => {
    const res = await actions.regeneratePin.mutateAsync();
    if (res.ok) {
      setPinError(null);
      toast('Generated a new pairing PIN');
    } else {
      toast(res.error ?? 'Could not generate a new PIN');
    }
  };

  const revokeClient = async (clientId: string, clientName: string) => {
    const res = await actions.revokeClient.mutateAsync(clientId);
    if (res.ok) toast(`Unpaired ${clientName}`);
    else toast(res.error ?? `Could not unpair ${clientName}`);
  };

  const connectedByClientId = new Map<string, string>();
  for (const c of snap?.connectedClients ?? []) {
    if (!connectedByClientId.has(c.clientId)) connectedByClientId.set(c.clientId, c.remoteAddress);
  }

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="LAN Connect" back fallback="/settings" />
      <div className={settingsUi.body}>
        <p className="mx-4 mb-4 type-body-tall text-secondary">
          Control playback on this PC from BitChord Android over your local Wi-Fi or Tailscale VPN. Audio stays local on
          your computer.
        </p>

        {/* Host Controls */}
        <h2 className={settingsUi.sectionHeaderFirst}>Receiver</h2>
        <section className={settingsUi.group}>
          <Toggle
            label="Allow remote control on local network"
            detail={statusLine}
            icon={<Wifi size={18} />}
            checked={snap?.enabled ?? false}
            disabled={!snap || actions.setEnabled.isPending}
            onChange={(on) => {
              void actions.setEnabled.mutateAsync(on).then((res) => {
                if (!res.ok) toast(res.error ?? 'Could not update LAN Connect');
              });
            }}
          />

          <div className={`${settingsUi.row} gap-3`}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Laptop size={18} />
            </span>
            <span className={settingsUi.rowText}>
              <span>Device name</span>
              <span className={settingsUi.rowDetail}>Shown when discovering this computer from Android.</span>
            </span>
            <div className="flex items-center gap-2">
              <input
                className={settingsUi.input}
                type="text"
                maxLength={64}
                value={deviceName}
                placeholder="BitChord PC"
                aria-label="Device name"
                onChange={(e) => setDeviceName(e.currentTarget.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') void saveDeviceName();
                }}
              />
              <button
                type="button"
                className={settingsUi.secondaryButton}
                disabled={!snap || actions.setDeviceName.isPending || deviceName.trim() === snap.deviceName}
                onClick={() => void saveDeviceName()}
              >
                Save
              </button>
            </div>
          </div>

          <div className={`${settingsUi.row} gap-3`}>
            <span className={settingsUi.rowText}>
              <span>Network addresses</span>
              <span className={settingsUi.rowDetail}>
                {snap && snap.addresses.length > 0
                  ? snap.addresses.map((ip) => `${ip}:${snap.port}`).join('  ·  ')
                  : 'No LAN IPv4 address detected'}
              </span>
            </span>
            <button
              type="button"
              className={settingsUi.secondaryButton}
              disabled={actions.refreshAddresses.isPending}
              onClick={() => {
                void actions.refreshAddresses.mutateAsync().then(() => toast('Network addresses refreshed'));
              }}
            >
              <span className="inline-flex items-center gap-1.5">
                <RefreshCw size={14} />
                Refresh
              </span>
            </button>
          </div>
        </section>

        {/* Pairing */}
        {snap?.enabled && (
          <>
            <h2 className={settingsUi.sectionHeader}>Pair Android</h2>
            <section className={settingsUi.group}>
              {snap.pairingLink && <QrCard link={snap.pairingLink} />}

              <div className={`${settingsUi.row} gap-3`}>
                <span className={settingsUi.rowIcon} aria-hidden="true">
                  <KeyRound size={18} />
                </span>
                <span className={settingsUi.rowText}>
                  <span>Pairing PIN</span>
                  <span className={settingsUi.rowDetail}>4 to 6 digits required once when pairing a new phone.</span>
                </span>
                <div className="flex flex-wrap items-center justify-end gap-2">
                  <input
                    className="w-[108px] rounded-[10px] border-0 bg-quaternary px-3 py-[7px] text-center font-mono type-body-emphasized tracking-[0.16em] text-primary shadow-[inset_0_1px_2px_rgb(0_0_0/0.12)] outline-none focus-visible:ring-2 focus-visible:ring-key/60"
                    type="text"
                    inputMode="numeric"
                    maxLength={6}
                    value={pinInput}
                    aria-label="Pairing PIN"
                    onChange={(e) => {
                      setPinInput(e.currentTarget.value.replace(/[^0-9]/g, '').slice(0, 6));
                      setPinError(null);
                    }}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter') void savePin();
                    }}
                  />
                  <button
                    type="button"
                    className={settingsUi.secondaryButton}
                    disabled={actions.setCustomPin.isPending || pinInput === snap.pin}
                    onClick={() => void savePin()}
                  >
                    Set PIN
                  </button>
                  <button
                    type="button"
                    className={settingsUi.secondaryButton}
                    disabled={actions.regeneratePin.isPending}
                    onClick={() => void regeneratePin()}
                  >
                    New PIN
                  </button>
                </div>
              </div>

              {pinError && <p className="px-4 pb-3 type-callout text-red">{pinError}</p>}

              {snap.pairingLink && (
                <div className={`${settingsUi.row} gap-3`}>
                  <span className={settingsUi.rowText}>
                    <span>Pairing link</span>
                    <span className={`${settingsUi.rowDetail} truncate font-mono`}>
                      {primaryHost}:{snap.port}
                    </span>
                  </span>
                  <button
                    type="button"
                    className={settingsUi.primaryButton}
                    onClick={() => void copyText(snap.pairingLink!, 'Pairing link copied')}
                  >
                    <span className="inline-flex items-center gap-1.5">
                      <Copy size={14} />
                      Copy link
                    </span>
                  </button>
                </div>
              )}
            </section>
          </>
        )}

        {/* Paired & Connected Devices */}
        <h2 className={settingsUi.sectionHeader}>
          Paired Devices {snap && snap.pairedClients.length > 0 ? `(${snap.pairedClients.length})` : ''}
        </h2>
        <section className={settingsUi.group}>
          {!snap || snap.pairedClients.length === 0 ? (
            <div className={settingsUi.row}>
              <span className={settingsUi.rowDetail}>No paired phones yet.</span>
            </div>
          ) : (
            snap.pairedClients.map((client) => {
              const liveIp = connectedByClientId.get(client.clientId);
              return (
                <div key={client.clientId} className={`${settingsUi.row} gap-3`}>
                  <span className={settingsUi.rowIcon} aria-hidden="true">
                    <Smartphone size={18} />
                  </span>
                  <span className={settingsUi.rowText}>
                    <span className="inline-flex items-center gap-2">
                      <span>{client.clientName}</span>
                      {liveIp && <span className={settingsUi.dot} title="Connected" />}
                    </span>
                    <span className={settingsUi.rowDetail}>
                      {liveIp ? `Connected · ${liveIp}` : `Paired · ${client.platform}`}
                    </span>
                  </span>
                  <button
                    type="button"
                    className={settingsUi.secondaryButton}
                    disabled={actions.revokeClient.isPending}
                    onClick={() => void revokeClient(client.clientId, client.clientName)}
                  >
                    <span className="inline-flex items-center gap-1.5">
                      <Trash2 size={14} />
                      Unpair
                    </span>
                  </button>
                </div>
              );
            })
          )}
        </section>
      </div>
    </div>
  );
}
