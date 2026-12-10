import type { ButtonHTMLAttributes, ReactNode, Ref } from 'react'
import { Icon, type IconName } from './Icon'
import { Tooltip } from './Tooltip'

export type ButtonVariant = 'default' | 'primary' | 'danger' | 'invisible'
export type ButtonSize = 'sm' | 'md'

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: ButtonVariant
  /** `md` is 28 px high, `sm` 24 px (UX §1.2). */
  size?: ButtonSize
  icon?: IconName
  trailingIcon?: IconName
  ref?: Ref<HTMLButtonElement>
  children?: ReactNode
}

export function buttonClass(variant: ButtonVariant, size: ButtonSize, extra?: string): string {
  return ['sk-button', `sk-button-${variant}`, `sk-button-${size}`, extra].filter(Boolean).join(' ')
}

/** A button with a visible label. `type="button"` unless set, so it never submits a form by accident. */
export function Button({
  variant = 'default',
  size = 'md',
  icon,
  trailingIcon,
  className,
  type = 'button',
  children,
  ...rest
}: ButtonProps) {
  return (
    <button type={type} className={buttonClass(variant, size, className)} {...rest}>
      {icon && <Icon name={icon} size={size === 'sm' ? 12 : 16} />}
      {children}
      {trailingIcon && <Icon name={trailingIcon} size={size === 'sm' ? 12 : 16} />}
    </button>
  )
}

export interface IconButtonProps extends Omit<
  ButtonHTMLAttributes<HTMLButtonElement>,
  'aria-label' | 'children' | 'title'
> {
  icon: IconName
  /** Required: the accessible name and, word for word, the tooltip (UX §1.6). */
  label: string
  variant?: ButtonVariant
  size?: ButtonSize
  tooltipSide?: 'top' | 'right' | 'bottom' | 'left'
  ref?: Ref<HTMLButtonElement>
}

/** An icon-only button. Its label is both its `aria-label` and its tooltip, so the two never differ. */
export function IconButton({
  icon,
  label,
  variant = 'invisible',
  size = 'md',
  tooltipSide,
  className,
  type = 'button',
  ...rest
}: IconButtonProps) {
  return (
    <Tooltip content={label} side={tooltipSide}>
      <button
        type={type}
        aria-label={label}
        className={buttonClass(variant, size, `sk-icon-button ${className ?? ''}`.trim())}
        {...rest}
      >
        <Icon name={icon} size={size === 'sm' ? 12 : 16} />
      </button>
    </Tooltip>
  )
}
