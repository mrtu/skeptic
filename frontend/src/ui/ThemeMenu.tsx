import * as Menu from '@radix-ui/react-dropdown-menu'
import { IconButton } from './Button'
import { Icon, type IconName } from './Icon'
import { setThemeChoice, THEME_CHOICES, THEME_LABELS, useTheme, type ThemeChoice } from './theme'

const ICONS: Record<ThemeChoice, IconName> = {
  system: 'device-desktop',
  light: 'sun',
  dark: 'moon',
}

/** The header's theme switch: System, Light or Dark, remembered per browser. `⇧D` cycles through them. */
export function ThemeMenu() {
  const { choice } = useTheme()
  return (
    <Menu.Root modal={false}>
      <Menu.Trigger asChild>
        <IconButton
          icon={ICONS[choice]}
          label={`Theme: ${THEME_LABELS[choice]}`}
          tooltipSide="bottom"
          className="sk-theme-button"
        />
      </Menu.Trigger>
      <Menu.Portal>
        <Menu.Content className="sk-menu" align="end" sideOffset={4} collisionPadding={8}>
          <Menu.Label className="sk-menu-heading">Theme</Menu.Label>
          <Menu.RadioGroup
            value={choice}
            onValueChange={(value) => setThemeChoice(value as ThemeChoice)}
          >
            {THEME_CHOICES.map((option) => (
              <Menu.RadioItem key={option} value={option} className="sk-menu-item">
                <Icon name={ICONS[option]} className="sk-menu-icon" />
                <span className="sk-menu-text">
                  <span className="sk-menu-label">{THEME_LABELS[option]}</span>
                </span>
                <Menu.ItemIndicator className="sk-menu-check">
                  <Icon name="check" />
                </Menu.ItemIndicator>
              </Menu.RadioItem>
            ))}
          </Menu.RadioGroup>
        </Menu.Content>
      </Menu.Portal>
    </Menu.Root>
  )
}
