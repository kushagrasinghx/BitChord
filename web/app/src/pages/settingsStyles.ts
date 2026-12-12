/*
 * Grouped inset rows, the settings idiom the app uses elsewhere: the
 * Extension, Settings, Discord and Listen Together pages.
 */

const row = 'relative flex items-center justify-between px-4 py-[14px] type-title-3 hairline-[16px] transition-colors duration-150 hover:bg-white/5';
const integration = 'relative grid items-center gap-x-3 px-4 py-[11px] type-title-3 hairline-[52px]';
const fieldLook = 'rounded-[10px] border-0 bg-quaternary px-3 py-[7px] type-body text-primary shadow-[inset_0_1px_2px_rgb(0_0_0/0.12)] outline-none placeholder:text-tertiary focus-visible:ring-2 focus-visible:ring-key/60';
const field = `w-[220px] flex-none ${fieldLook}`;

export const settingsUi = {
  /** The page title and its rows as one column, centred in the page. */
  centered: 'mx-auto max-w-[calc(640px+2*var(--body-gutter))]',
  body: 'mx-(--body-gutter) mt-5 mb-[120px] max-w-[640px]',
  group: 'overflow-hidden rounded-[14px] bg-quinary shadow-[0_4px_20px_rgb(0_0_0/0.18)] ring-1 ring-white/10',
  sectionHeader: 'mx-4 mt-8 mb-2 type-subhead-emphasized uppercase text-secondary tracking-[0.12em] opacity-80',
  sectionHeaderFirst: 'mx-4 mt-0 mb-2 type-subhead-emphasized uppercase text-secondary tracking-[0.12em] opacity-80',
  footer: 'mx-4 mt-2 type-callout text-secondary',

  row,
  /** A row holding a switch, a select or a field: the whole row is its label. */
  controlRow: `${row} cursor-pointer gap-4`,
  rowText: 'flex min-w-0 flex-1 flex-col gap-0.5',
  /** The leading glyph on a settings row, in the same 24px slot as an integration's icon. */
  rowIcon: 'grid size-6 flex-none place-items-center text-secondary',
  /** A row's name where the control follows it rather than the label wrapping both. */
  rowLabel: 'flex-1',
  rowDetail: 'type-callout text-secondary',
  value: 'inline-flex items-center gap-1.5 text-right type-body-reduced text-secondary',
  dot: 'size-2 rounded-full bg-green',

  /** Download rows: browser logo, title and detail, chevron. */
  download:
    'relative grid grid-cols-[28px_minmax(0,1fr)_auto] items-center gap-x-4 px-4 py-[11px] hover:bg-quinary hairline-[60px]',
  updateDot: 'size-2.5 justify-self-center rounded-full bg-key',
  downloadText: 'flex min-w-0 flex-col gap-0.5',
  downloadTitle: 'type-title-3-emphasized text-key',
  downloadDetail: 'type-body text-secondary',
  chevron: 'text-tertiary',
  steps: 'mx-4 mt-2.5 list-decimal ps-[18px] type-body-tall text-secondary [&>li+li]:mt-1',

  /** Integration rows: a coloured app-icon square, the name, the state. */
  integration: `${integration} grid-cols-[24px_minmax(0,1fr)_auto]`,
  /** An integration row without the icon square. */
  integrationPlain: `${integration} grid-cols-[minmax(0,1fr)_auto]`,
  integrationIcon: 'grid size-6 place-items-center rounded-[6px] text-white',
  integrationName: 'min-w-0',
  /** Settings: an integration row that opens a page of its own. */
  linkRow: 'w-full cursor-pointer text-start hover:bg-quaternary',
  /** A row's own action, after its status (Connect, Disconnect). */
  inlineButton: 'ml-2 rounded-[12px] bg-quaternary px-2.5 py-[3px] type-callout-emphasized text-primary disabled:opacity-50',
  inlineLink: 'text-key',

  switch: [
    'relative h-[22px] w-[38px] flex-none cursor-pointer appearance-none rounded-[11px] bg-quaternary transition-[background-color] duration-200 checked:bg-green',
    'after:absolute after:top-0.5 after:left-0.5 after:size-[18px] after:rounded-full after:bg-white after:shadow-[0_1px_3px_rgb(0_0_0/0.3)] after:transition-[translate] after:duration-200 checked:after:translate-x-4',
  ].join(' '),
  input: field,
  /** The same field, filling what the row leaves (a URL). */
  inputWide: `min-w-0 flex-1 ${fieldLook}`,
  /** A row's main action beside a field (Join, Add). */
  primaryButton: 'flex-none rounded-pill bg-key-bg px-4 py-1.5 type-body-emphasized text-on-key disabled:opacity-45',
  /** Its quieter sibling (Test, Remove), the same size. */
  secondaryButton: 'flex-none rounded-pill bg-quaternary px-4 py-1.5 type-body-emphasized text-primary hover:bg-tertiary/30 disabled:opacity-45',
};
