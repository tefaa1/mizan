import { useInfiniteQuery } from '@tanstack/react-query'
import { ExternalLink, ShieldOff, UserPlus, Users } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { z } from 'zod'
import { Form, FormActions, SubmitButton } from '@/components/form/Form'
import { DateField, MoneyField, SelectField } from '@/components/form/fields'
import { useZodForm } from '@/components/form/use-zod-form'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { defineStatuses, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { ReasonDialog } from '@/features/approvals/ReasonDialog'
import { useSession } from '@/features/auth/session'
import { APPROVAL_ROLES, isOpenGrant, type NewRoleGrant, type RoleGrant, ROLES, sortGrants, type User, usersQuery, useGrantRole, useRevokeGrant } from '@/features/users/api'
import { t, tOr } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { flattenPages, pagedTotal } from '@/lib/query'

const GRANT_STATUS = defineStatuses({
  ACTIVE: { tone: 'positive', label: 'users.grant.ACTIVE' },
  PENDING: { tone: 'progress', label: 'users.grant.PENDING' },
  REVOKED: { tone: 'neutral', label: 'users.grant.REVOKED' },
  REJECTED: { tone: 'negative', label: 'users.grant.REJECTED' },
  EXPIRED: { tone: 'neutral', label: 'users.grant.EXPIRED' },
})

function roleLabel(role: string | undefined): string {
  return role ? tOr(`users.role.${role}`, role) : '—'
}

function GrantChip({ grant }: { grant: RoleGrant }) {
  const status = statusChipProps(GRANT_STATUS, grant.state)
  return (
    <StatusChip
      {...status}
      label={grant.state === 'ACTIVE' ? roleLabel(grant.role) : t('users.grant.roleState', { role: roleLabel(grant.role), state: status.label })}
      data-testid={`users-grant-${grant.id}`}
    />
  )
}

const columns: DataTableColumn<User>[] = [
  {
    id: 'user',
    header: t('users.col.user'),
    minWidth: 220,
    cell: (user) => (
      <span className="flex min-w-0 flex-col">
        <BidiText className="truncate font-medium">{user.displayName}</BidiText>
        <span className="truncate text-xs text-ink-3">{user.title ?? user.email}</span>
      </span>
    ),
  },
  { id: 'persona', header: t('users.col.persona'), width: 150, cell: (user) => <span className="code-id text-ink-2">{user.persona}</span> },
  {
    id: 'roles',
    header: t('users.col.roles'),
    minWidth: 260,
    cell: (user) => {
      const grants = sortGrants(user.grants ?? []).filter(isOpenGrant)
      return grants.length === 0 ? (
        <span className="text-ink-3">{t('users.noRoles')}</span>
      ) : (
        <span className="flex flex-wrap gap-1">
          {grants.map((grant) => (
            <GrantChip key={grant.id} grant={grant} />
          ))}
        </span>
      )
    },
  },
  {
    id: 'status',
    header: t('users.col.status'),
    width: 110,
    cell: (user) => <StatusChip tone={user.active === false ? 'neutral' : 'positive'} label={user.active === false ? t('users.inactive') : t('users.active')} state={user.active === false ? 'INACTIVE' : 'ACTIVE'} />,
  },
]

/**
 * Screen 24: users and their role grants. The admin grants a role (pending with a ROLE_GRANT approval for roles with
 * approval or money permissions, active at once otherwise) and revokes one with a reason; the owner sees the list and
 * decides pending grants in the approvals inbox. Segregation of duties (no self-grant, no self-revoke) is the API's.
 */
export function UsersPage() {
  const session = useSession()
  const canManage = session.can('admin:users')
  const users = useInfiniteQuery(usersQuery)
  const rows = flattenPages(users.data)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const selected = rows.find((user) => user.id === selectedId) ?? null

  return (
    <div>
      <PageHeader eyebrow={t('users.eyebrow')} title={t('users.users.title')} description={t('users.users.summary')} />
      <DataTable
        data-testid="users-table"
        label={t('users.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(user) => user.id ?? ''}
        rowTestId={(user) => `users-row-${user.persona ?? user.id}`}
        loading={users.isPending}
        error={users.error}
        onRetry={() => void users.refetch()}
        hasMore={users.hasNextPage}
        onLoadMore={() => void users.fetchNextPage()}
        loadingMore={users.isFetchingNextPage}
        totalCount={pagedTotal(users.data)}
        onRowActivate={(user) => setSelectedId(user.id ?? null)}
        selectedRowId={selectedId}
        empty={{ icon: Users, title: t('users.empty.title'), description: t('users.empty.description') }}
      />
      <UserDrawer user={selected} canManage={canManage} onClose={() => setSelectedId(null)} />
    </div>
  )
}

function UserDrawer({ user, canManage, onClose }: { user: User | null; canManage: boolean; onClose: () => void }) {
  const [granting, setGranting] = useState(false)
  const [revoking, setRevoking] = useState<RoleGrant | null>(null)
  const revoke = useRevokeGrant()
  const grants = sortGrants(user?.grants ?? [])
  const name = user?.displayName ?? ''

  return (
    <>
      <Drawer
        open={user !== null}
        onOpenChange={(open) => !open && onClose()}
        eyebrow={t('users.detail.eyebrow')}
        title={user ? <BidiText>{user.displayName}</BidiText> : ''}
        description={user?.title}
        data-testid="users-drawer"
        footer={
          user && canManage ? (
            <Button onClick={() => setGranting(true)} data-testid="users-grant-role">
              <UserPlus aria-hidden />
              {t('users.grant.action')}
            </Button>
          ) : undefined
        }
      >
        {user ? (
          <div className="space-y-5">
            <KeyValue
              layout="inline"
              items={[
                { label: t('users.detail.email'), value: user.email ?? '—' },
                { label: t('users.detail.persona'), value: user.persona ?? '—', mono: true },
                { label: t('users.detail.app'), value: user.app ?? '—', mono: true },
                { label: t('users.col.status'), value: user.active === false ? t('users.inactive') : t('users.active') },
              ]}
            />
            <section className="space-y-2">
              <h3 className="eyebrow">{t('users.detail.grants')}</h3>
              {grants.length === 0 ? <p className="text-[13px] text-ink-3">{t('users.detail.noGrants')}</p> : null}
              <ul className="space-y-2">
                {grants.map((grant) => (
                  <li key={grant.id} className="rounded-md border border-line p-3" data-testid={`users-grant-card-${grant.id}`}>
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <span className="flex items-center gap-2">
                        <span className="font-medium">{roleLabel(grant.role)}</span>
                        <StatusChip {...statusChipProps(GRANT_STATUS, grant.state)} />
                      </span>
                      {canManage && isOpenGrant(grant) ? (
                        <Button variant="outline" size="sm" onClick={() => setRevoking(grant)} data-testid={`users-revoke-${grant.id}`}>
                          <ShieldOff aria-hidden />
                          {t('users.revoke.action', { role: roleLabel(grant.role) })}
                        </Button>
                      ) : null}
                    </div>
                    <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-xs">
                      <dt className="text-ink-3">{t('users.detail.validity')}</dt>
                      <dd>
                        {grant.validFrom ? (
                          <>
                            <BusinessDate value={grant.validFrom} />
                            {grant.validTo ? (
                              <>
                                {' – '}
                                <BusinessDate value={grant.validTo} />
                              </>
                            ) : null}
                          </>
                        ) : (
                          t('users.detail.always')
                        )}
                      </dd>
                      {grant.amountCapMinor !== undefined && grant.amountCapMinor !== null ? (
                        <>
                          <dt className="text-ink-3">{t('users.detail.cap')}</dt>
                          <dd>
                            <Money minor={grant.amountCapMinor} currency="EGP" />
                          </dd>
                        </>
                      ) : null}
                      <dt className="text-ink-3">{t('users.detail.entities')}</dt>
                      <dd>{grant.entityIds && grant.entityIds.length > 0 ? grant.entityIds.length : t('users.detail.allEntities')}</dd>
                    </dl>
                    {grant.grantedByName ? <p className="mt-1 text-xs text-ink-3">{t('users.detail.grantedBy', { name: grant.grantedByName })}</p> : null}
                    {grant.state === 'PENDING' && grant.approvalRequestId ? (
                      <Link to="/app/approvals?view=pending&subject=ROLE_GRANT" className="mt-1 inline-flex items-center gap-1 text-xs text-money underline-offset-2 hover:underline" data-testid={`users-grant-approval-${grant.id}`}>
                        {t('users.detail.approval')}
                        <ExternalLink aria-hidden className="size-3" />
                      </Link>
                    ) : null}
                  </li>
                ))}
              </ul>
              {!canManage ? <p className="text-xs text-ink-3">{t('users.detail.readOnly')}</p> : null}
            </section>
          </div>
        ) : null}
      </Drawer>
      {user ? <GrantDialog open={granting} onOpenChange={setGranting} user={user} /> : null}
      <ReasonDialog
        open={revoking !== null}
        onOpenChange={(open) => !open && setRevoking(null)}
        title={t('users.revoke.title', { role: roleLabel(revoking?.role), name })}
        description={t('users.revoke.description')}
        label={t('users.revoke.reason')}
        hint={t('users.revoke.reasonHint')}
        submitLabel={t('users.revoke.submit')}
        maxLength={500}
        testId="users-revoke-dialog"
        onSubmit={async (reason) => {
          if (!revoking?.id) return
          await revoke.mutateAsync({ id: revoking.id, reason })
          toast.success(t('users.revoke.done', { role: roleLabel(revoking.role), name }))
        }}
      />
    </>
  )
}

type GrantValues = { role: string; validFrom: string | null; validTo: string | null; amountCapMinor: number | null }

function GrantDialog({ open, onOpenChange, user }: { open: boolean; onOpenChange: (open: boolean) => void; user: User }) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-md" data-testid="users-grant-dialog">
        <DialogHeader>
          <DialogTitle>{t('users.grant.title', { name: user.displayName ?? '' })}</DialogTitle>
          <DialogDescription className="text-pretty">{t('users.grant.description')}</DialogDescription>
        </DialogHeader>
        {open ? <GrantForm user={user} onDone={() => onOpenChange(false)} /> : null}
      </DialogContent>
    </Dialog>
  )
}

function GrantForm({ user, onDone }: { user: User; onDone: () => void }) {
  const grant = useGrantRole()
  const [problem, setProblem] = useState<string | null>(null)
  const held = new Set((user.grants ?? []).filter(isOpenGrant).map((item) => item.role))
  const schema = z
    .object({
      role: z.string({ error: t('users.grant.roleRequired') }).min(1, { error: t('users.grant.roleRequired') }),
      validFrom: z.string().nullable(),
      validTo: z.string().nullable(),
      amountCapMinor: z.number().int().nonnegative().nullable(),
    })
    .refine((values) => !values.validFrom || !values.validTo || values.validTo >= values.validFrom, { path: ['validTo'], error: t('users.grant.invalidRange') })
  const form = useZodForm(schema, { defaultValues: { role: '', validFrom: null, validTo: null, amountCapMinor: null } })
  const role = form.watch('role')

  const submit = async (values: GrantValues) => {
    const body: NewRoleGrant = { userId: user.id ?? '', role: values.role }
    if (values.validFrom) body.validFrom = values.validFrom
    if (values.validTo) body.validTo = values.validTo
    if (values.amountCapMinor !== null) body.amountCapMinor = values.amountCapMinor
    try {
      const created = await grant.mutateAsync(body)
      const vars = { role: roleLabel(values.role), name: user.displayName ?? '' }
      if (created?.state === 'PENDING') toast.info(t('users.grant.donePending', vars))
      else toast.success(t('users.grant.doneActive', vars))
      onDone()
    } catch (error) {
      const problemError = toProblemError(error)
      setProblem(problemError.message)
      throw problemError
    }
  }

  return (
    <Form form={form} onSubmit={submit} data-testid="users-grant-form">
      {problem ? (
        <p role="alert" data-testid="users-grant-problem" className="text-xs text-negative">
          {problem}
        </p>
      ) : null}
      <SelectField<GrantValues>
        name="role"
        label={t('users.grant.role')}
        required
        options={ROLES.map((value) => ({ value, label: roleLabel(value), disabled: held.has(value) }))}
      />
      {role && APPROVAL_ROLES.has(role) ? (
        <p className="text-xs text-ink-2" role="status" data-testid="users-grant-needs-approval">
          {t('users.grant.needsApproval')}
        </p>
      ) : null}
      <div className="grid gap-3 sm:grid-cols-2">
        <DateField<GrantValues> name="validFrom" label={t('users.grant.validFrom')} description={t('users.grant.validHint')} />
        <DateField<GrantValues> name="validTo" label={t('users.grant.validTo')} />
      </div>
      <MoneyField<GrantValues> name="amountCapMinor" label={t('users.grant.cap')} description={t('users.grant.capHint')} currency="EGP" />
      <FormActions>
        <Button type="button" variant="ghost" onClick={onDone}>
          {t('common.cancel')}
        </Button>
        <SubmitButton data-testid="users-grant-submit">{t('users.grant.submit')}</SubmitButton>
      </FormActions>
    </Form>
  )
}
