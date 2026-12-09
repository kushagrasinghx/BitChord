import { Monitor, Smartphone } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { desktop, useDesktopConnect, useDesktopSettings, useSetDesktopSettings } from '@/desktop';
import { Toggle } from './IntegrationSettings';
import { LinkRow } from './SettingsPage';
import { settingsUi } from './settingsStyles';

/** Desktop app window behaviour. */
export default function DesktopSettingsPage() {
  const settings = useDesktopSettings();
  const set = useSetDesktopSettings();
  const { data: connect } = useDesktopConnect();
  const mac = desktop?.platform === 'darwin';
  const connectValue = !connect
    ? 'Control from Android'
    : !connect.enabled
      ? 'Off'
      : connect.connectedClients.length > 0
        ? `Connected · ${connect.connectedClients[0]!.clientName}`
        : connect.running
          ? `Ready · port ${connect.port}`
          : 'Starting…';

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Desktop" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label={mac ? 'Keep in Menu Bar When Closed' : 'Keep in System Tray When Closed'}
            detail={
              mac
                ? 'Closing the window keeps the music playing. Quit from the menu bar icon or with ⌘Q.'
                : 'Closing the window keeps the music playing. Quit from the tray icon.'
            }
            icon={<Monitor size={18} />}
            checked={settings.data?.closeToTray ?? true}
            onChange={(on) => set.mutate({ closeToTray: on })}
          />
          {desktop?.connect && (
            <LinkRow to="/settings/connect" icon={<Smartphone size={18} />} title="LAN Connect" value={connectValue} />
          )}
        </section>
      </div>
    </div>
  );
}
