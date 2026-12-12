import { BackButton } from './BackButton';

/** The page title row (report §1, `.header-nav`), with a way back on sub-pages. */
export function PageHeader({ title, back = false, fallback }: { title: string; back?: boolean; fallback?: string }) {
  return (
    <div className="mx-(--body-gutter) pt-10">
      <div className="flex items-center gap-3">
        {back && <BackButton fallback={fallback} />}
        <h1 className="min-w-0 type-header-emphasized tracking-[-0.02em]">{title}</h1>
      </div>
    </div>
  );
}
