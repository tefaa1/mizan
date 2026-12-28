import { Check, Copy } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Button } from '@/components/ui/button'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { t } from '@/i18n'

type CopyButtonProps = {
  value: string
  /** Accessible name, e.g. "Copy journal number". */
  label: string
}

/** Small icon button that copies a value (ids, references) and confirms with a check mark. */
export function CopyButton({ value, label }: CopyButtonProps) {
  const [copied, setCopied] = useState(false)

  useEffect(() => {
    if (!copied) return
    const timer = setTimeout(() => setCopied(false), 1500)
    return () => clearTimeout(timer)
  }, [copied])

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value)
      setCopied(true)
    } catch {
      setCopied(false)
    }
  }

  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <Button type="button" variant="ghost" size="icon-xs" aria-label={label} onClick={() => void copy()} className="text-ink-3">
          {copied ? <Check className="text-money" /> : <Copy />}
        </Button>
      </TooltipTrigger>
      <TooltipContent>{copied ? t('kit.copy.copied') : label}</TooltipContent>
    </Tooltip>
  )
}
