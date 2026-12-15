import { Laptop, Monitor, Plus, Smartphone, Wifi } from 'lucide-react';
import { useEffect, useState } from 'react';
import type { ConnectAddon, ConnectDevice } from '@bitchord/shared/connect';
import { ensureAddonsLoaded, useAddons } from '@/addons/store';
import { PageHeader } from '@/components/PageHeader';
import { forgetDevice, hasAddon, installAddon, pairWith, rescan, setConnect, useConnect } from '@/connect/session';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/**
 * Settings → Connect to Phone: the desktop half of BitChord Connect. Whether
 * phones on this network can be played on, what this computer is called on
 * them, the phones paired with it, and each one's addons, to add here.
 */
export default function ConnectSettingsPage() {
  const snapshot = useConnect((s) => s.snapshot);
  const [name, setName] = useState<string | null>(null);
  useEffect(() => void rescan(), []);
  useEffect(() => void ensureAddonsLoaded(), []);
  // Re-render when this computer's own addons change, so "Added" shows.
  useAddons((s) => s.sources);

  const devices = snapshot?.devices ?? [];
  const paired = devices.filter((d) => d.paired);
  const found = devices.filter((d) => !d.paired);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Connect to Phone" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label="Find Phones on This Network"
            detail="Play on BitChord for Android over the same Wi-Fi or Ethernet, the phone's hotspot, or USB tethering. Only phones you pair can be controlled."
            icon={<Wifi size={18} />}
            checked={snapshot?.enabled ?? true}
            onChange={(on) => void setConnect({ enabled: on })}
          />
          <div className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon}>{snapshot?.form === 'desktop' ? <Monitor size={18} /> : <Laptop size={18} />}</span>
            <span className={settingsUi.rowText}>
              <span>Name</span>
              <span className={settingsUi.rowDetail}>What phones call this computer.</span>
            </span>
            <input
              className={settingsUi.input}
              value={name ?? snapshot?.name ?? ''}
              maxLength={60}
              onChange={(e) => setName(e.currentTarget.value)}
              onBlur={() => {
                if (name !== null) void setConnect({ name: name.trim() || null });
                setName(null);
              }}
              onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()}
            />
          </div>
          <div className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} />
            <span className={settingsUi.rowText}>
              <span>Show As</span>
              <span className={settingsUi.rowDetail}>The icon phones show for it.</span>
            </span>
            <span className="flex gap-1.5">
              {(['laptop', 'desktop'] as const).map((form) => (
                <button
                  key={form}
                  className={snapshot?.form === form ? settingsUi.primaryButton : settingsUi.secondaryButton}
                  onClick={() => void setConnect({ form })}
                >
                  {form === 'laptop' ? 'Laptop' : 'Desktop'}
                </button>
              ))}
            </span>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>Your Phones</h2>
        <section className={settingsUi.group}>
          {paired.length === 0 && (
            <div className={settingsUi.controlRow}>
              <span className={settingsUi.rowIcon}>
                <Smartphone size={18} />
              </span>
              <span className={settingsUi.rowText}>
                <span>No phones paired yet</span>
                <span className={settingsUi.rowDetail}>Open BitChord on your phone on this network, then pair it below.</span>
              </span>
            </div>
          )}
          {paired.map((d) => (
            <PhoneRow key={d.id} device={d} />
          ))}
        </section>

        {found.length > 0 && (
          <>
            <h2 className={settingsUi.sectionHeader}>Phones on This Network</h2>
            <section className={settingsUi.group}>
              {found.map((d) => (
                <div key={d.id} className={settingsUi.controlRow}>
                  <span className={settingsUi.rowIcon}>
                    <Smartphone size={18} />
                  </span>
                  <span className={settingsUi.rowText}>
                    <span>{d.name}</span>
                    {snapshot?.pairing?.deviceId === d.id && snapshot.pairing.code ? (
                      <span className={settingsUi.rowDetail}>
                        Code <b className="font-mono text-primary">{snapshot.pairing.code}</b> — accept it on the phone
                      </span>
                    ) : (
                      <span className={settingsUi.rowDetail}>BitChord for Android</span>
                    )}
                  </span>
                  <button className={settingsUi.primaryButton} onClick={() => void pairWith(d.id)}>
                    Pair
                  </button>
                </div>
              ))}
            </section>
          </>
        )}
        <p className={settingsUi.footer}>
          A paired phone reconnects by itself, after a restart or a new IP address. Its address is looked up again each time: by
          name on the network, where it was last, and as the gateway when this computer is on its hotspot or USB tether.
        </p>
      </div>
    </div>
  );
}

function PhoneRow({ device }: { device: ConnectDevice }) {
  const addons = device.addons ?? [];
  return (
    <div className="border-b border-white/8 last:border-b-0">
      <div className={settingsUi.controlRow}>
        <span className={settingsUi.rowIcon}>
          <Smartphone size={18} />
        </span>
        <span className={settingsUi.rowText}>
          <span>{device.name}</span>
          <span className={settingsUi.rowDetail}>
            {device.connected
              ? device.state?.active && device.state.track
                ? `Playing ${device.state.track.title}`
                : 'Connected'
              : 'Not on this network'}
          </span>
        </span>
        <button className={settingsUi.secondaryButton} onClick={() => void forgetDevice(device.id)}>
          Forget
        </button>
      </div>
      {addons.length > 0 && (
        <div className="px-4 pb-3">
          <div className="mb-1 type-footnote text-secondary">Addons on {device.name}</div>
          {addons.map((addon) => (
            <AddonRow key={addon.url} addon={addon} />
          ))}
        </div>
      )}
    </div>
  );
}

function AddonRow({ addon }: { addon: ConnectAddon }) {
  const here = hasAddon(addon.url);
  const phoneOnly = addon.kind === 'module';
  return (
    <div className="flex items-center gap-2 py-1">
      <span className="min-w-0 flex-1 truncate type-callout text-primary">{addon.name}</span>
      {phoneOnly ? (
        <span className="type-footnote text-tertiary">Phone only</span>
      ) : here ? (
        <span className="type-footnote text-secondary">Added</span>
      ) : (
        <button className={settingsUi.inlineButton} onClick={() => void installAddon(addon)}>
          <Plus size={12} className="inline" /> Add
        </button>
      )}
    </div>
  );
}
