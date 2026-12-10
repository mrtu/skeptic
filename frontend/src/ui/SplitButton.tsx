import * as Menu from '@radix-ui/react-dropdown-menu'
import { buttonClass, type ButtonSize, type ButtonVariant } from './Button'
import { Icon, type IconName } from './Icon'
import { usePortalContainer } from './portal'
import { Tooltip } from './Tooltip'

export interface SplitButtonItem {
  label: string
  onSelect: () => void
  disabled?: boolean
  icon?: IconName
  /** A second line in the menu: what the action does or costs. */
  description?: string
}

export interface SplitButtonProps {
  /** Says what will happen: Review, Re-review, Carry forward, View (UX §1.1). */
  label: string
  onClick: () => void
  items: readonly SplitButtonItem[]
  /** The menu trigger's accessible name and tooltip. */
  menuLabel?: string
  icon?: IconName
  variant?: Exclude<ButtonVariant, 'invisible'>
  size?: ButtonSize
  disabled?: boolean
  /** The primary button's tooltip, when its label does not say it all. */
  tooltip?: string
}

/**
 * A primary action with the others in a menu (UX §1.1). The menu is Radix's with `modal={false}`: no scroll lock,
 * whose helper would add a `<style>` element (UX §2.3).
 */
export function SplitButton({
  label,
  onClick,
  items,
  menuLabel = 'More actions',
  icon,
  variant = 'default',
  size = 'md',
  disabled = false,
  tooltip,
}: SplitButtonProps) {
  const container = usePortalContainer()
  const primary = (
    <button
      type="button"
      className={buttonClass(variant, size, 'sk-split-primary')}
      onClick={onClick}
      disabled={disabled}
    >
      {icon && <Icon name={icon} size={size === 'sm' ? 12 : 16} />}
      {label}
    </button>
  )
  return (
    <span className="sk-split-button">
      {tooltip ? <Tooltip content={tooltip}>{primary}</Tooltip> : primary}
      <Menu.Root modal={false}>
        <Tooltip content={menuLabel}>
          <Menu.Trigger asChild>
            <button
              type="button"
              aria-label={menuLabel}
              className={buttonClass(variant, size, 'sk-split-trigger')}
              // A disabled action disables its menu too, so nothing starts twice (UX6-3)
              disabled={disabled || items.length === 0}
            >
              <Icon name="chevron-down" size={size === 'sm' ? 12 : 16} />
            </button>
          </Menu.Trigger>
        </Tooltip>
        <Menu.Portal container={container}>
          <Menu.Content className="sk-menu" align="end" sideOffset={4} collisionPadding={8}>
            {items.map((item) => (
              <Menu.Item
                key={item.label}
                className="sk-menu-item"
                disabled={item.disabled}
                onSelect={item.onSelect}
              >
                {item.icon ? (
                  <Icon name={item.icon} className="sk-menu-icon" />
                ) : (
                  <span className="sk-menu-icon" />
                )}
                <span className="sk-menu-text">
                  <span className="sk-menu-label">{item.label}</span>
                  {item.description && (
                    <span className="sk-menu-description">{item.description}</span>
                  )}
                </span>
              </Menu.Item>
            ))}
          </Menu.Content>
        </Menu.Portal>
      </Menu.Root>
    </span>
  )
}
