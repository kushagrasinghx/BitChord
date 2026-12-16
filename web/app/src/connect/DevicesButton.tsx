import { Check, Laptop, Loader2, MonitorSmartphone, Settings, Smartphone, Tablet } from 'lucide-react';
import { useNavigate } from 'react-router';
import { useEffect, useRef, useState } from 'react';
import type { ConnectDevice } from '@bitchord/shared/connect';
import { Menu } from '@/components/Menu';
import { cancelPairing, pairWith, rescan, takeBack, transferTo, useConnect } from './session';

/**
 * The player pill's devices button, as Spotify's "Connect to a device": where
 * the music is playing, and the phones on this network it could play on.
 * Lit while a phone is the one playing. Pairing starts here, and its code
 * shows here until the phone accepts.
 */
export function DevicesButton({ className }: { className: string }) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const ref = useRef<HTMLButtonElement>(null);
  const remote = useConnect((s) => s.remote);
  const enabled = useConnect((s) => s.snapshot?.enabled ?? false);
  if (!enabled && !remote) return null;
  return (
    <>
      <button
        ref={ref}
        className={className}
        aria-label="Devices"
        aria-pressed={remote !== null || anchor !== null}
        onClick={() => setAnchor(anchor ? null : ref.current)}
      >
        <Smartphone size={18} strokeWidth={1.75} className={remote ? 'text-[var(--color-key,#fa2d48)]' : undefined} />
      </button>
      {anchor && (
        <Menu anchor={anchor} placement="above-end" label="Devices" onClose={() => setAnchor(null)} panelClassName="w-[300px]">
          <DevicesPanel onDone={() => setAnchor(null)} />
        </Menu>
      )}
    </>
  );
}

function DevicesPanel({ onDone }: { onDone: () => void }) {
  const navigate = useNavigate();
  const snapshot = useConnect((s) => s.snapshot);
  const remote = useConnect((s) => s.remote);
  // Look again each time it opens: a phone that just joined shows up while it is open.
  useEffect(() => void rescan(), []);
  const devices = snapshot?.devices ?? [];
  const pairing = snapshot?.pairing ?? null;
  const ready = devices.filter((d) => d.paired && d.connected);
  const found = devices.filter((d) => !d.paired);
  const away = devices.filter((d) => d.paired && !d.connected);

  return (
    <div className="flex flex-col gap-1 p-2">
      <Header>Current device</Header>
      <Row
        icon={snapshot?.form === 'desktop' ? <MonitorSmartphone size={18} /> : <Laptop size={18} />}
        title="This computer"
        subtitle={snapshot?.name}
        active={!remote}
        onClick={() => {
          takeBack();
          onDone();
        }}
      />
      {ready.length > 0 && <Header>Play on</Header>}
      {ready.map((d) => (
        <Row
          key={d.id}
          icon={iconOf(d)}
          title={d.name}
          subtitle={subtitleOf(d, remote === d.id)}
          active={remote === d.id}
          onClick={() => {
            if (remote !== d.id) void transferTo(d.id);
            onDone();
          }}
        />
      ))}
      {pairing && (pairing.status === 'connecting' || pairing.status === 'waiting') && (
        <div className="mx-1 mt-1 rounded-[12px] bg-white/8 p-3">
          <div className="type-footnote text-secondary">Pairing with {pairing.name}</div>
          {pairing.code ? (
            <>
              <div className="mt-1 font-mono text-[26px] tracking-[0.2em] text-primary">
                {pairing.code.slice(0, 3)} {pairing.code.slice(3)}
              </div>
              <div className="type-footnote text-secondary">Check the phone shows the same code, and tap Pair there.</div>
            </>
          ) : (
            <Loader2 size={18} className="mt-2 animate-spin text-secondary" />
          )}
          <button className="mt-2 type-footnote text-secondary underline" onClick={() => void cancelPairing()}>
            Cancel
          </button>
        </div>
      )}
      {pairing && (pairing.status === 'declined' || pairing.status === 'failed') && (
        <div className="mx-1 type-footnote text-secondary">
          {pairing.status === 'declined' ? `${pairing.name} said no.` : `Couldn’t pair with ${pairing.name}.`}
        </div>
      )}
      {found.length > 0 && <Header>Phones on this network</Header>}
      {found.map((d) => (
        <Row
          key={d.id}
          icon={iconOf(d)}
          title={d.name}
          subtitle="Pair to play on it"
          onClick={() => void pairWith(d.id)}
          trailing={<span className="rounded-pill bg-white/12 px-2.5 py-0.5 type-footnote text-primary">Pair</span>}
        />
      ))}
      {away.length > 0 && <Header>Paired, not here</Header>}
      {away.map((d) => (
        <Row key={d.id} icon={iconOf(d)} title={d.name} subtitle="Open BitChord on it, on this network" disabled />
      ))}
      {devices.length === 0 && (
        <p className="px-2 py-1.5 type-footnote text-secondary">
          Open BitChord on your phone, on the same Wi-Fi, its hotspot or USB tethering. It shows up here to pair.
        </p>
      )}
      <div className="mx-2 my-1 h-px bg-white/10" />
      <Row
        icon={<Settings size={18} />}
        title="Connect to Phone Settings"
        subtitle="Name, paired phones, addons"
        onClick={() => {
          onDone();
          navigate('/settings/connect');
        }}
      />
    </div>
  );
}

function Header({ children }: { children: string }) {
  return <div className="px-2 pt-1.5 pb-0.5 type-caption-1-emphasized text-tertiary uppercase">{children}</div>;
}

function Row(props: {
  icon: React.ReactNode;
  title: string;
  subtitle?: string;
  active?: boolean;
  disabled?: boolean;
  trailing?: React.ReactNode;
  onClick?: () => void;
}) {
  return (
    <button
      className="flex w-full items-center gap-3 rounded-[10px] px-2 py-1.5 text-start hover:bg-white/8 disabled:opacity-50 disabled:hover:bg-transparent"
      disabled={props.disabled}
      onClick={props.onClick}
    >
      <span className={`grid size-8 place-items-center rounded-full ${props.active ? 'bg-white/18 text-primary' : 'bg-white/8 text-secondary'}`}>
        {props.icon}
      </span>
      <span className="min-w-0 flex-1">
        <span className={`block truncate type-callout ${props.active ? 'font-semibold text-primary' : 'text-primary'}`}>{props.title}</span>
        {props.subtitle && <span className="block truncate type-footnote text-secondary">{props.subtitle}</span>}
      </span>
      {props.trailing ?? (props.active ? <Check size={16} className="text-primary" /> : null)}
    </button>
  );
}

function iconOf(d: ConnectDevice) {
  return d.form === 'tablet' ? <Tablet size={18} /> : <Smartphone size={18} />;
}

function subtitleOf(d: ConnectDevice, active: boolean): string {
  if (active) return d.state?.playing ? 'Playing' : 'Paused';
  const s = d.state;
  if (s?.active && s.playing && s.track) return `Playing ${s.track.title}`;
  return 'BitChord · Same network';
}
