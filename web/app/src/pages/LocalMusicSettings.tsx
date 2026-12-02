import { useEffect } from 'react';
import { allowAccess, chooseFolder, forgetFolder, rescan, startLocalLibrary, useLocalLibrary } from '@/data/local/library';
import { localMusicSupported, useLocalSettings } from '@/data/local/settings';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** A row with its own action at the end: Choose, Allow, Rescan, Remove. */
function ActionRow({ title, detail, action, onClick }: { title: string; detail?: string; action: string; onClick: () => void }) {
  return (
    <div className={settingsUi.integrationPlain}>
      <span className={`${settingsUi.integrationName} ${settingsUi.rowText}`}>
        <span>{title}</span>
        {detail && <span className={`${settingsUi.rowDetail} truncate`}>{detail}</span>}
      </span>
      <button className={settingsUi.inlineButton} onClick={onClick}>
        {action}
      </button>
    </div>
  );
}

/**
 * Local Music (the phone's SettingsSheet LOCAL_MUSIC): the folder, Rescan,
 * and Filter non-music audio. The phone's "Use all audio folders" has no
 * equivalent here (the app can only read a folder it was handed), so the
 * folder can be removed instead.
 */
export function LocalMusicSettings() {
  const supported = localMusicSupported();
  const { folder, access, files, scanning, error } = useLocalLibrary();
  const filter = useLocalSettings((s) => s.filterNonMusic);
  const setFilter = useLocalSettings((s) => s.setFilterNonMusic);
  useEffect(() => {
    if (supported) void startLocalLibrary();
  }, [supported]);
  if (!supported) return null;
  return (
    <>
      <h2 className={settingsUi.sectionHeader}>Local Music</h2>
      <section className={settingsUi.group}>
        <ActionRow title="Folder" detail={folder ?? 'None chosen'} action={folder ? 'Change' : 'Choose'} onClick={() => void chooseFolder()} />
        {folder && access !== null && access !== 'granted' && (
          <ActionRow title={`Allow access to ${folder}`} detail="Access to this folder lapsed." action="Allow" onClick={() => void allowAccess()} />
        )}
        {folder && (
          <ActionRow
            title="Rescan"
            detail={scanning !== null ? `Scanning… ${scanning} files` : `${files.length} ${files.length === 1 ? 'file' : 'files'}`}
            action="Rescan"
            onClick={() => void rescan()}
          />
        )}
        {folder && <ActionRow title="Remove Folder" detail="Forgets the folder and its index. Your files aren’t touched." action="Remove" onClick={() => void forgetFolder()} />}
        <Toggle
          label="Filter Non-Music Audio"
          detail="Hides clips under 30 seconds, WAV files, voice notes, recordings and system sounds."
          checked={filter}
          onChange={setFilter}
        />
      </section>
      {error && <p className={settingsUi.footer}>{error}</p>}
    </>
  );
}
