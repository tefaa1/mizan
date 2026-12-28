import { ShieldOff } from 'lucide-react'
import { Link } from 'react-router'
import { NAV_ENTRIES } from '@/app/features'
import { homePathFor } from '@/app/nav'
import { describeRule, type PermissionRule } from '@/app/permissions'
import { EmptyState } from '@/components/kit/EmptyState'
import { Button } from '@/components/ui/button'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'

/** Shown in place of a page the persona's role may not open (the API would answer 403 anyway). */
export function NoAccess({ permission }: { permission: PermissionRule }) {
  const { me, can } = useSession()
  return (
    <div className="pt-6" data-testid="no-access">
      <EmptyState
        icon={ShieldOff}
        title={t('shell.noAccess.title')}
        description={t('shell.noAccess.detail', { name: me.user.displayName, title: me.user.title, permission: describeRule(permission) })}
        action={
          <Button variant="outline" asChild>
            <Link to={homePathFor(NAV_ENTRIES, can)}>{t('shell.noAccess.home')}</Link>
          </Button>
        }
      />
    </div>
  )
}
